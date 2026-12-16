<script setup lang="ts">
import { isFutureBusinessDay } from '@/utils/businessDate'
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { productionApi as productionApiBase } from '@/api/production'
import ImageUpload from '@/components/ImageUpload.vue'
import SkuMatrix from '@/components/SkuMatrix.vue'
import { addDaysStr, reloadOnConflict, todayStr } from '@/components/doc/docUtils'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import type { NodeReportAction, ProductionItem, ProductionNode } from '@/types/production'
import type { FileVO } from '@/types/system'
import { formatDate, formatQty } from '@/utils/format'
import { ApiError } from '@/utils/request'
import { orNull } from '@/views/basic/common'
import { bindCompanyApi } from '@/utils/companyScope'
import { hasCutQty, useCutMatrix } from './cutMatrix'
const productionApi = bindCompanyApi(productionApiBase, () => props.companyId)

/**
 * 生产单详情的两个节点对话框（docs/api/05 §1.4、§3.3、§4）：
 *
 *   <ProdNodeDialogs v-model:report-visible="a" v-model:plan-visible="b" :order-id="id" :total-qty="d.totalQty"
 *                    :nodes="d.nodes" :items="d.items" :sizes="d.sizes" :initial-node-id="nodeId" @updated="refresh" />
 *
 * 报进度：
 * - 上面一排节点（报过完成的带绿勾），选中的下面写计划起止和"上次 张三 11-20 报的"
 * - 实际开始默认节点原来的实际开始，没有用今天；未完成节点的实际完成不预填（不会一提交就报成完成，PRD §6.7.3），已完成节点带出原来的完成日期（仍可修改）
 * - "只报开始"不发实际完成；节点已经报过完成时灰掉，旁边写原因
 * - 照片追加到节点上，已有几张写出来
 * - "裁剪"节点（RFC 023 §21）：不填完成数量，填颜色 × 尺码的裁床数（到现在为止裁了多少，和"登记裁床数"同一份），
 *   节点件数由后端按裁床数加起来；只发改了的格子
 * 改节点计划：一个节点一行，计划开始、计划完成能改，实际完成只读。
 * 两个对话框都有"没保存的修改"提示；换节点算重新开始填
 */
const reportVisible = defineModel<boolean>('reportVisible', { required: true })
const planVisible = defineModel<boolean>('planVisible', { required: true })

const props = defineProps<{
  orderId: string
  companyId: string
  totalQty: number
  planRevision: number
  nodes: ProductionNode[]
  items: ProductionItem[]
  sizes: string[]
  initialNodeId?: string | null
}>()

const emit = defineEmits<{
  updated: []
}>()

// ---------- 报进度 ----------
const activeNodeId = ref<string | null>(null)
const submitting = ref(false)

const reportForm = reactive({
  actualStart: null as string | null,
  actualFinish: null as string | null,
  doneQty: null as number | null,
  remark: '',
  photos: [] as FileVO[],
  cutQtys: {} as Record<string, number>,
})
const reportGuard = useUnsavedChanges(reportForm, reportVisible, {
  identity: () => (activeNodeId.value ? `${props.orderId}:${activeNodeId.value}` : null),
})
const cut = useCutMatrix(() => props.items)
const isCut = computed(() => currentNode.value?.nodeCode === 'CUT')
const cutTotal = computed(() => cut.total(reportForm.cutQtys))

async function fillCutByOrderQty() {
  if (hasCutQty(reportForm.cutQtys)) {
    const ok = await ElMessageBox.confirm('格子里已有裁床数，确定按加工数覆盖？', '按加工数填', {
      confirmButtonText: '覆盖填入',
      cancelButtonText: '取消',
    }).then(() => true, () => false)
    if (!ok) return
  }
  reportForm.cutQtys = cut.byOrderQty()
}

async function clearCutQtys() {
  if (!hasCutQty(reportForm.cutQtys)) return
  const ok = await ElMessageBox.confirm('确定清空当前已填的全部裁床数？', '清空裁床数', {
    confirmButtonText: '清空',
    cancelButtonText: '取消',
  }).then(() => true, () => false)
  if (!ok) return
  reportForm.cutQtys = {}
}

const currentNode = computed(() => props.nodes.find((n) => n.id === activeNodeId.value))
const finished = computed(() => !!currentNode.value?.actualFinish)
const lastReport = computed(() => {
  const n = currentNode.value
  if (!n?.lastReportByName || !n.lastReportTime) return ''
  return `上次 ${n.lastReportByName} ${formatDate(n.lastReportTime).slice(5)} 报的`
})

function resetReportForm(node: ProductionNode | undefined) {
  reportForm.actualStart = node?.actualStart ?? todayStr()
  reportForm.actualFinish = node?.actualFinish ?? null
  reportForm.doneQty = node?.doneQty ?? null
  reportForm.remark = ''
  reportForm.photos = []
  reportForm.cutQtys = cut.initial()
  reportGuard.markSaved()
}

watch(
  reportVisible,
  (on) => {
    if (!on) activeNodeId.value = null
  },
  { flush: 'sync' },
)

watch(reportVisible, (on) => {
  if (!on) return
  const firstOpen = props.nodes.find((n) => !n.actualFinish) ?? props.nodes[0]
  activeNodeId.value = props.initialNodeId ?? firstOpen?.id ?? null
  resetReportForm(currentNode.value)
})

async function selectNode(node: ProductionNode) {
  if (node.id === activeNodeId.value) return
  if (reportGuard.dirty.value) {
    try { await ElMessageBox.confirm('此节点有没保存的修改或上传中的照片，换节点后会丢弃。', '换节点', { confirmButtonText: '放弃并换节点', cancelButtonText: '继续编辑' }) } catch { return }
    reportGuard.discardDraft()
  }
  reportGuard.discardUploads()
  activeNodeId.value = node.id
  resetReportForm(node)
}

const disableFuture = (d: Date) => isFutureBusinessDay(d)

async function submitReport(action: NodeReportAction) {
  const node = currentNode.value
  if (!node || !(await reportGuard.waitForUploads())) return
  if (action === 'START' && !reportForm.actualStart) {
    ElMessage.warning('填实际开始')
    return
  }
  submitting.value = true
  try {
    const res = await productionApi.report(props.orderId, node.id, {
      action,
      actualStart: reportForm.actualStart || null,
      // 只报开始不发实际完成；报完成没填就是今天（后端按 null 处理）
      actualFinish: action === 'START' ? null : reportForm.actualFinish || null,
      // 数量不预填整单件数：原来点"只报开始"就把整单件数记成完成数（走查 T-7d453c）。只报开始只发填了的；报完成没填按整单。
      // 裁剪节点不发件数，发裁床数（后端加起来当件数）
      doneQty: isCut.value ? null : action === 'FINISH' ? (reportForm.doneQty ?? props.totalQty) : reportForm.doneQty,
      cutItems: isCut.value ? cut.changed(reportForm.cutQtys) : undefined,
      remark: orNull(reportForm.remark),
      photos: reportForm.photos,
    })
    const msg = `${node.nodeName}已报${action === 'FINISH' ? '完成' : '开始'}`
    ElMessage.success(res.warning ? `${msg}：${res.warning}` : msg)
    reportGuard.markSaved()
    reportVisible.value = false
    emit('updated')
  } finally {
    submitting.value = false
  }
}

// ---------- 改节点计划 ----------
interface PlanRow {
  nodeId: string
  nodeName: string
  planStart: string
  planFinish: string
  actualFinish: string | null
}
const planRows = ref<PlanRow[]>([])
const savingPlan = ref(false)
const editingPlanRevision = ref(0)
const planGuard = useUnsavedChanges(planRows, planVisible)
const shiftDir = ref<1 | -1>(1)
const shiftDays = ref<number | null>(null)
const unfinishedPlanCount = computed(() => planRows.value.filter((r) => !r.actualFinish).length)

watch(planVisible, (on) => {
  if (!on) return
  shiftDir.value = 1
  shiftDays.value = null
  editingPlanRevision.value = props.planRevision
  planRows.value = props.nodes.map((n) => ({
    nodeId: n.id,
    nodeName: n.nodeName,
    planStart: n.planStart,
    planFinish: n.planFinish,
    actualFinish: n.actualFinish,
  }))
  planGuard.markSaved()
})

function applyPlanShift() {
  const days = shiftDays.value
  if (!days || days < 1) return
  const delta = shiftDir.value * days
  let count = 0
  for (const row of planRows.value) {
    if (row.actualFinish) continue
    row.planStart = addDaysStr(row.planStart, delta)
    row.planFinish = addDaysStr(row.planFinish, delta)
    count++
  }
  if (!count) {
    ElMessage.info('没有未完成的节点可调整')
    return
  }
  ElMessage.success(`已将 ${count} 个未完成节点${shiftDir.value > 0 ? '推迟' : '提前'} ${days} 天，保存后生效`)
}

async function savePlan() {
  const bad = planRows.value.find((r) => !r.planStart || !r.planFinish || r.planFinish < r.planStart)
  if (bad) {
    ElMessage.warning(`${bad.nodeName}：计划完成不能早于计划开始`)
    return
  }
  savingPlan.value = true
  try {
    await productionApi.updatePlan(
      props.orderId,
      { planRevision: editingPlanRevision.value, nodes: planRows.value.map(({ nodeId, planStart, planFinish }) => ({ nodeId, planStart, planFinish })) },
    )
    ElMessage.success('节点计划改好了')
    planGuard.markSaved()
    planVisible.value = false
    emit('updated')
  } catch (e) {
    reloadOnConflict(e, async () => { planGuard.markSaved(); planVisible.value = false; emit('updated') })
    if (!(e instanceof ApiError)) throw e
  } finally {
    savingPlan.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="reportVisible"
    title="报进度"
    :width="isCut ? '760px' : '560px'"
    :close-on-click-modal="false"
    :before-close="reportGuard.beforeClose"
  >
    <div class="node-chips">
      <button
        v-for="n in nodes"
        :key="n.id"
        type="button"
        class="n-chip"
        :class="{ active: n.id === activeNodeId }"
        @click="selectNode(n)"
      >
        <el-icon v-if="n.actualFinish" class="done-mark"><Select /></el-icon>
        {{ n.nodeName }}
      </button>
    </div>

    <template v-if="currentNode">
      <p class="plan-line dim num">
        计划 {{ formatDate(currentNode.planStart) }} ~ {{ formatDate(currentNode.planFinish) }}
        <template v-if="lastReport"> · {{ lastReport }}</template>
        <span v-if="finished" class="warn-text"> · 这个节点已经报过完成</span>
      </p>

      <el-form label-position="top" class="form-grid">
        <el-form-item label="实际开始">
          <el-date-picker v-model="reportForm.actualStart" type="date" value-format="YYYY-MM-DD" :disabled-date="disableFuture" />
        </el-form-item>
        <el-form-item label="实际完成">
          <el-date-picker
            v-model="reportForm.actualFinish"
            type="date"
            value-format="YYYY-MM-DD"
            :disabled-date="disableFuture"
            placeholder="报完成时不填就是今天"
          />
        </el-form-item>
        <el-form-item v-if="isCut" class="span-all">
          <div class="cut-head num">
            <span>裁床数<span class="dim">（到现在为止每个颜色尺码裁了多少，合计 {{ formatQty(cutTotal) }} 件，就是这个节点的件数）</span></span>
            <span class="cut-acts">
              <button type="button" class="hdr-btn" @click="clearCutQtys">清空</button>
              <button type="button" class="hdr-btn primary" @click="fillCutByOrderQty">按加工数填</button>
            </span>
          </div>
          <SkuMatrix v-model="reportForm.cutQtys" :sizes="sizes" :colors="cut.colors.value" :skus="cut.cells.value" :max="cut.maxOf" :error="cut.tooFew" :sub="cut.sub" />
        </el-form-item>
        <el-form-item v-else label="完成数量">
          <el-input-number v-model="reportForm.doneQty" :min="0" :precision="0" :controls="false" :placeholder="`报完成不填按整单 ${totalQty} 件`" style="width: 220px" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="reportForm.remark" maxlength="120" />
        </el-form-item>
        <el-form-item class="span-all">
          <template #label>
            照片<span v-if="currentNode.photos.length" class="dim">（这个节点已经有 {{ currentNode.photos.length }} 张，再传是追加）</span>
          </template>
          <ImageUpload v-model="reportForm.photos" :max="9" />
        </el-form-item>
      </el-form>
    </template>

    <template #footer>
      <el-button @click="reportVisible = false">取消</el-button>
      <el-button :disabled="finished" :loading="submitting" @click="submitReport('START')">只报开始</el-button>
      <el-button type="primary" :loading="submitting" @click="submitReport('FINISH')">报完成</el-button>
    </template>
  </el-dialog>

  <el-dialog
    v-model="planVisible"
    title="改节点计划"
    width="620px"
    :close-on-click-modal="false"
    :before-close="planGuard.beforeClose"
  >
    <div v-if="unfinishedPlanCount > 0" class="plan-shift">
      <span class="dim">未完成节点整体</span>
      <el-segmented v-model="shiftDir" size="small" :options="[{ label: '推迟', value: 1 }, { label: '提前', value: -1 }]" />
      <el-input-number v-model="shiftDays" size="small" :min="1" :max="365" :precision="0" :controls="false" placeholder="天数" class="shift-days" />
      <span class="dim">天</span>
      <el-button size="small" :disabled="!shiftDays || shiftDays < 1" @click="applyPlanShift">应用</el-button>
    </div>
    <el-table :data="planRows" row-key="nodeId" size="small" class="node-plan-table">
      <el-table-column label="节点" prop="nodeName" width="100" />
      <el-table-column label="计划开始">
        <template #default="{ row }">
          <el-date-picker v-model="row.planStart" size="small" type="date" value-format="YYYY-MM-DD" :clearable="false" />
        </template>
      </el-table-column>
      <el-table-column label="计划完成">
        <template #default="{ row }">
          <el-date-picker v-model="row.planFinish" size="small" type="date" value-format="YYYY-MM-DD" :clearable="false" />
        </template>
      </el-table-column>
      <el-table-column label="实际完成" width="100" class-name="num">
        <template #default="{ row }">{{ row.actualFinish ? formatDate(row.actualFinish) : '—' }}</template>
      </el-table-column>
    </el-table>
    <template #footer>
      <el-button @click="planVisible = false">取消</el-button>
      <el-button type="primary" :loading="savingPlan" @click="savePlan">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.node-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 10px;
}

.n-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-height: 32px;
  padding: 5px 12px;
  font: inherit;
  font-size: 12.5px;
  cursor: pointer;
  background: var(--lm-subtle);
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius);
}

.n-chip.active {
  background: var(--lm-accent-bg);
  border-color: var(--lm-accent);
}

.done-mark {
  color: var(--lm-done-text);
}

.plan-line {
  margin: 0 0 10px;
  font-size: 12px;
}

.warn-text {
  color: var(--lm-pending-text);
}

.form-grid :deep(.el-input-number),
.form-grid :deep(.el-date-editor) {
  width: 100%;
}

.node-plan-table :deep(.el-date-editor) {
  width: 100%;
  min-width: 0;
}

.plan-shift {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
  font-size: 12.5px;
}

.shift-days {
  width: 72px;
}

.span-all {
  grid-column: 1 / -1;
}

.cut-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  width: 100%;
  margin-bottom: 6px;
  font-size: 12.5px;
  line-height: 1.4;
}

.cut-acts {
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: 10px;
}

</style>
