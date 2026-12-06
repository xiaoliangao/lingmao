<script setup lang="ts">
import { useLatestRequest } from '@/composables/useLatestRequest'
import { routeId } from '@/utils/entityId'
import { computed, nextTick, onActivated, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { countApi as countApiBase } from '@/api/inventory'
import BlankState from '@/components/BlankState.vue'
import DataPick, { type PickedRows } from '@/components/DataPick.vue'
import DocLogList from '@/components/DocLogList.vue'
import ImportDialog from '@/components/ImportDialog.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import UserSelect from '@/components/UserSelect.vue'
import DocAttachments from '@/components/doc/DocAttachments.vue'
import MoreActions, { type MoreItem } from '@/components/doc/MoreActions.vue'
import { isItem, reloadOnConflict, runDocAction } from '@/components/doc/docUtils'
import { useNextAudit } from '@/composables/useNextAudit'
import { useDict } from '@/composables/useDict'
import { useTabsStore } from '@/stores/tabs'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { useUserStore } from '@/stores/user'
import type { MaterialPickRow } from '@/types/basic'
import type { DocAction } from '@/types/biz'
import {
  COUNT_LOG_ACTION,
  COUNT_PURPOSE_LABEL,
  COUNT_STATUS,
  type CountAction,
  type CountDetail,
  type CountItem,
} from '@/types/inventory'
import type { FileVO } from '@/types/system'
import { formatDate, formatDateTime, formatQty } from '@/utils/format'
import { isComposing } from '@/utils/ime'
import { ApiError } from '@/utils/request'
import { confirmRemove, orNull } from '@/views/basic/common'
import { bindCompanyApi } from '@/utils/companyScope'
import { restoreDraftValue } from '@/utils/draft'
import {
  adjacentCountSkuId,
  fillVisibleUnfilledWithBook,
  filterCountItems,
  hasCountDiff,
  liveCountDiff,
  type CountLineFilter,
} from './countHelpers'
const countApi = bindCompanyApi(countApiBase, () => detail.value?.companyId)

/**
 * 物料盘点单详情（/stock-takes/:id，docs/api/04 §1.5、§3.5、§4）。草稿时详情页就是表单：
 * 实盘数、备注、盘点日期、盘点人在页面上直接改，useUnsavedChanges 跟踪，加载完、保存完 markSaved。
 * - 页头：导出盘点表、导回实盘数、保存、提交、审核过账 / 驳回；加物料、没填的按账面数填、重新取账面数、撤回、反审核、删除在"更多"里
 * - 有没保存的改动时点提交、加物料、重新取账面数：先存再做
 * - "没填的按账面数填"只改页面，标成没保存，点保存才生效
 * - 1002：保留本地草稿，确认放弃后才取最新；审核没过（1001 盘亏后库存是负的）弹清单
 */
const route = useRoute()
const router = useRouter()
const tabs = useTabsStore()
const user = useUserStore()

const id = routeId(route.params.id)
const path = route.path
const units = useDict('unit')

const detail = ref<CountDetail | null>(null)
const notFound = ref(false)
const loadError = ref<string | null>(null)
const saving = ref(false)
const lineFilter = ref<CountLineFilter>('ALL')
const keyword = ref('')
/** "没填实盘"页签里本轮刚填过的行先留着（方便紧接着写备注或回车跳下一行），切页签或保存后再收 */
const pinnedUnfilledIds = reactive(new Set<string>())
const qtyInputEls = new Map<string, HTMLInputElement>()
const skuPicking = ref(false)
const importVisible = ref(false)
const logRef = ref<InstanceType<typeof DocLogList>>()

const draftHead = reactive({
  countDate: '',
  counterId: null as string | null,
  counterName: '' as string | null,
  remark: '',
})
const draftItems = ref<CountItem[]>([])

const can = (a: CountAction) => detail.value?.actions.includes(a) ?? false
const editable = computed(() => detail.value?.status === 'DRAFT' && can('edit'))

const guard = useUnsavedChanges(() => (editable.value ? { draftHead, items: draftItems.value.map((i) => [i.materialSkuId, i.countedQty, i.remark]) } : null), undefined, { restore(value) {
  if (!value || typeof value !== 'object' || !('items' in value) || !Array.isArray(value.items)) return
  if ('draftHead' in value) restoreDraftValue(draftHead, value.draftHead)
  for (const saved of value.items) {
    if (!Array.isArray(saved)) continue
    const row = draftItems.value.find((item) => item.materialSkuId === saved[0])
    if (!row) continue
    if (saved[1] === null || typeof saved[1] === 'number') row.countedQty = saved[1]
    if (saved[2] === null || typeof saved[2] === 'string') row.remark = saved[2]
  }
} })

function syncFromDetail(d: CountDetail) {
  detail.value = d
  draftHead.countDate = d.countDate
  draftHead.counterId = d.counterId
  draftHead.counterName = d.counterName
  draftHead.remark = d.remark ?? ''
  draftItems.value = structuredClone(d.items)
  pinnedUnfilledIds.clear()
  guard.markSaved()
}

watch(lineFilter, () => {
  pinnedUnfilledIds.clear()
})

function setQtyInputRef(skuId: string, el: unknown) {
  if (!el) {
    qtyInputEls.delete(skuId)
    return
  }
  const root = (el as { $el?: HTMLElement }).$el ?? (el as HTMLElement)
  const input = root?.querySelector?.('input')
  if (input) qtyInputEls.set(skuId, input)
}

function onCountedChange(row: CountItem, val?: number | null) {
  if (lineFilter.value === 'UNFILLED' && (val != null || row.countedQty != null)) {
    pinnedUnfilledIds.add(row.materialSkuId)
  }
}

function onQtyEnter(event: KeyboardEvent, skuId: string) {
  if (isComposing(event)) return
  if (lineFilter.value === 'UNFILLED') pinnedUnfilledIds.add(skuId)
  const nextId = adjacentCountSkuId(filteredItems.value, skuId, event.shiftKey ? -1 : 1)
  if (!nextId) return
  void nextTick(() => {
    const input = qtyInputEls.get(nextId)
    if (!input) return
    input.focus()
    input.select()
  })
}

const detailRequest = useLatestRequest()
async function load() {
  const read = detailRequest.begin()
  loadError.value = null
  try {
    const d = await read.run(() => countApi.get(id))
    if (!read.current()) return
    syncFromDetail(d)
    tabs.rename(path, `盘点 ${d.no}`)
  } catch (e) {
    if (!read.current()) return
    if (e instanceof ApiError && e.code === 404) notFound.value = true
    else loadError.value = e instanceof Error ? e.message : '盘点单加载失败'
  }
}

onMounted(load)
let activated = false
onActivated(() => {
  if (!activated) {
    activated = true
    return
  }
  if (!notFound.value && !guard.dirty.value) void refresh()
})

async function refresh() {
  await load()
  logRef.value?.reload()
}

const liveDiff = liveCountDiff
const hasDiff = hasCountDiff
const unfilledCount = computed(() => draftItems.value.filter((i) => i.countedQty === null).length)
const filterOptions = computed(() => [
  { label: `全部 ${draftItems.value.length}`, value: 'ALL' },
  { label: `没填实盘 ${unfilledCount.value}`, value: 'UNFILLED' },
  { label: `有差异 ${draftItems.value.filter(hasDiff).length}`, value: 'DIFF' },
])
const filteredItems = computed(() => filterCountItems(draftItems.value, lineFilter.value, keyword.value, pinnedUnfilledIds))
const visibleUnfilledItems = computed(() => filteredItems.value.filter((i) => i.countedQty === null))
const emptyText = computed(() => {
  if (keyword.value.trim()) return '没有符合条件的物料，请调整搜索词或清空筛选'
  return lineFilter.value === 'ALL'
    ? '还没有物料：点「更多」里的「从物料库加物料」，或者导回实盘数'
    : lineFilter.value === 'UNFILLED'
      ? '实盘数都填了'
      : '没有差异'
})
const showAdjusted = computed(() => detail.value?.status === 'APPROVED')
const haveSkuIds = computed(() => draftItems.value.map((i) => i.materialSkuId))

function removeLine(row: CountItem) {
  draftItems.value = draftItems.value.filter((x) => x.materialSkuId !== row.materialSkuId)
}

function fillUnfilledWithBook() {
  const filledIds = fillVisibleUnfilledWithBook(filteredItems.value)
  if (lineFilter.value === 'UNFILLED') {
    for (const skuId of filledIds) pinnedUnfilledIds.add(skuId)
  }
  const rest = unfilledCount.value
  const tail = rest > 0 ? `（没显示的 ${rest} 行没填）` : ''
  ElMessage.success(filledIds.length ? `${filledIds.length} 行按账面数填了${tail}，点「保存」才生效` : '显示的行实盘数都填了')
}

async function saveDraft(silent = false): Promise<boolean> {
  if (!detail.value) return false
  if (!draftHead.counterId) {
    ElMessage.warning('先选盘点人')
    return false
  }
  saving.value = true
  try {
    const nextVer = await countApi.update(id, {
      version: detail.value.version,
      countDate: draftHead.countDate,
      counterId: draftHead.counterId,
      remark: orNull(draftHead.remark),
      items: draftItems.value.map((i) => ({
        materialSkuId: i.materialSkuId,
        countedQty: i.countedQty,
        remark: orNull(i.remark),
      })),
    })
    detail.value.version = nextVer
    guard.markSaved()
    if (!silent) ElMessage.success('存好了')
    await refresh()
    return true
  } catch (e) {
    // 冲突只在用户明确放弃后重取，不能静默抹掉实盘数。
    if (reloadOnConflict(e, refresh) || e instanceof ApiError) return false
    throw e
  } finally {
    saving.value = false
  }
}

async function onPickedSkus(rows: PickedRows) {
  if (!detail.value) return
  if (guard.dirty.value) {
    const ok = await saveDraft(true)
    if (!ok) return
  }
  const skuIds = (rows as MaterialPickRow[]).map((r) => r.skuId)
  if (!skuIds.length) return
  const updated = await countApi.addItems(id, { version: detail.value.version, skuIds })
  syncFromDetail(updated)
  ElMessage.success(`加好了，现在 ${updated.itemCount} 行`)
}

async function doRefreshBook() {
  if (!detail.value) return
  try {
    await ElMessageBox.confirm('取账面以后有过进出的行，按现在的库存重拍账面数、清空实盘数，要重数；没动过的行不变。', '重新取账面数', {
      confirmButtonText: '重新取',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  if (guard.dirty.value) {
    const ok = await saveDraft(true)
    if (!ok) return
  }
  const filled = new Set(detail.value.items.filter((i) => i.countedQty != null).map((i) => i.id))
  const updated = await countApi.refreshBook(id, { version: detail.value.version })
  syncFromDetail(updated)
  const cleared = updated.items.filter((i) => filled.has(i.id) && i.countedQty == null).length
  ElMessage.success(cleared ? `重新取好了：${cleared} 行有过进出，实盘数已清空，要重数` : '重新取好了，没有行有过进出')
}

async function doSubmit() {
  if (!detail.value) return
  if (guard.dirty.value) {
    const ok = await saveDraft(true)
    if (!ok) return
  }
  if (unfilledCount.value) {
    ElMessage.warning(`还有 ${unfilledCount.value} 行未填实盘数，请补填或点击「没填的按账面数填」`)
    lineFilter.value = 'UNFILLED'
    return
  }
  await doAct('submit')
}

/** 审完、驳回以后「审下一张」（RFC 025 §3），条件同首页待我审核 */
const nextAudit = useNextAudit(() => countApiBase.page({ page: 1, size: 20, status: ['PENDING'], auditForMe: true }))

async function doAct(act: Extract<DocAction, 'submit' | 'withdraw' | 'reject' | 'audit' | 'unaudit' | 'void'>) {
  const d = detail.value
  if (!d) return
  // 拍了账面数以后仓里又有进出：审核只按差异调，不冲销这段时间的进出（04 §3.5.8）
  const note =
    act === 'audit' && d.movesSinceBook > 0
      ? `取账面数以后这个仓又有 ${d.movesSinceBook} 笔进出，审核只按差异调。`
      : act === 'void'
        ? '库存不受影响（反审核时已经退回去了）；作废后这个仓能再开盘点单。'
        : undefined
  const ok = await runDocAction(act, d.no, d.version, (a, body, o) => countApi.act(id, a, body, o), { note, reload: refresh })
  if (!ok) return
  await refresh()
  if (act === 'audit' || act === 'reject') void nextAudit.find()
}

async function doRemove() {
  if (!detail.value) return
  await confirmRemove(`删除 ${detail.value.no}`, '草稿删除后找不回来，库存不受影响。')
  guard.markSaved()
  await countApi.remove(id)
  ElMessage.success(`已删除 ${detail.value.no}`)
  await router.push('/stock-takes')
  tabs.close(path, '/stock-takes')
}

type MoreCommand = 'add' | 'refreshBook' | 'withdraw' | 'unaudit' | 'remove' | 'void'
const moreItems = computed(() => {
  const items: (MoreItem<MoreCommand> | false)[] = [
    editable.value && { command: 'add', label: '从物料库加物料' },
    editable.value && can('refreshBook') && { command: 'refreshBook', label: '重新取账面数' },
    can('withdraw') && { command: 'withdraw', label: '撤回' },
    can('unaudit') && { command: 'unaudit', label: '反审核' },
    can('remove') && { command: 'remove', label: '删除', danger: true },
    can('void') && { command: 'void', label: '作废', danger: true },
  ]
  return items.filter(isItem)
})

function onMore(command: MoreCommand) {
  if (command === 'add') skuPicking.value = true
  else if (command === 'refreshBook') void doRefreshBook()
  else if (command === 'remove') void doRemove()
  else void doAct(command)
}

const canExport = computed(() => user.hasPerm('inventory:count:export'))
const canImport = computed(() => editable.value && user.hasPerm('inventory:count:import'))

async function openImport() {
  if (guard.dirty.value) {
    try {
      await ElMessageBox.confirm(
        '当前页面有未保存的实盘数或备注修改，导回实盘数将覆盖这些改动。是否继续？',
        '导回实盘数',
        { confirmButtonText: '继续导回', cancelButtonText: '取消', type: 'warning' },
      )
    } catch {
      return
    }
  }
  importVisible.value = true
}

function exportSheet() {
  if (detail.value) void countApi.sheet(id, detail.value.no)
}

// 传给子组件的取数函数在 script 里定义（模板里写引用 import 的箭头函数 vue-tsc 会报错）
const loadLogs = () => countApi.logs(id)
const loadFiles = () => countApi.attachments(id)
const saveFiles = (files: FileVO[]) => countApi.replaceAttachments(id, files)
const LOG_STATUSES = Object.fromEntries(Object.entries(COUNT_STATUS).map(([k, v]) => [k, v.label]))
</script>

<template>
  <div>
    <el-alert v-if="loadError" :title="loadError" type="error" :closable="false"><el-button @click="load">重试</el-button></el-alert>
    <PageHeader :title="detail ? detail.no : '物料盘点单'" :back="{ label: '物料盘点单', to: '/stock-takes' }">
      <template v-if="detail" #title>
        <StatusTag :tone="COUNT_STATUS[detail.status].tone">{{ COUNT_STATUS[detail.status].label }}</StatusTag>
      </template>

      <template v-if="detail" #actions>
        <el-button v-if="canExport" icon="Download" @click="exportSheet">导出盘点表</el-button>
        <el-button v-if="canImport" icon="Upload" @click="openImport">导回实盘数</el-button>
        <el-button v-if="editable" :loading="saving" @click="saveDraft(false)">保存</el-button>
        <el-button v-if="can('submit')" type="primary" :loading="saving" @click="doSubmit">提交</el-button>
        <el-button v-if="can('reject')" @click="doAct('reject')">驳回</el-button>
        <el-button v-if="can('audit')" type="primary" @click="doAct('audit')">审核过账</el-button>
        <MoreActions :items="moreItems" @command="onMore" />
        <el-button v-if="nextAudit.next.value" type="primary" @click="nextAudit.open()">{{ nextAudit.label.value }}</el-button>
      </template>
    </PageHeader>

    <BlankState v-if="notFound" title="这张盘点单不存在，可能已经删了">
      <el-button @click="router.push('/stock-takes')">回盘点单列表</el-button>
    </BlankState>

    <div v-else-if="detail" class="page detail">
      <div class="body">
        <div class="toolbar">
          <el-segmented v-model="lineFilter" :options="filterOptions" />
          <el-input
            v-model="keyword"
            size="small"
            clearable
            prefix-icon="Search"
            placeholder="SKU 码、名称、颜色、规格"
            class="kw"
          />
          <el-button v-if="editable && visibleUnfilledItems.length > 0" size="small" class="fill-btn" @click="fillUnfilledWithBook">
            没填的按账面数填（{{ visibleUnfilledItems.length }} 行）
          </el-button>
        </div>

        <el-table :data="filteredItems" row-key="materialSkuId" :empty-text="emptyText" scrollbar-always-on>
            <el-table-column label="#" prop="seq" width="56" class-name="num" />
            <el-table-column label="物料" min-width="200">
              <template #default="{ row }">
                <span class="code">{{ row.skuCode }}</span>
                <div class="dim small">{{ row.materialName }}<template v-if="row.colorName"> · {{ row.colorName }}</template><template v-if="row.spec"> · {{ row.spec }}</template></div>
              </template>
            </el-table-column>
            <el-table-column label="单位" width="60">
              <template #default="{ row }">{{ units.labelOf(row.stockUnit) }}</template>
            </el-table-column>
            <el-table-column label="账面数" width="100" class-name="num" align="right">
              <template #default="{ row }">{{ formatQty(row.bookQty) }}</template>
            </el-table-column>
            <el-table-column label="实盘数" width="120" class-name="num" align="right">
              <template #default="{ row }">
                <el-input-number
                  v-if="editable"
                  :ref="(el: unknown) => setQtyInputRef((row as CountItem).materialSkuId, el)"
                  v-model="row.countedQty"
                  size="small"
                  :min="0"
                  :precision="3"
                  :controls="false"
                  :value-on-clear="null"
                  placeholder="未填"
                  @update:model-value="(v: number | null | undefined) => onCountedChange(row as CountItem, v)"
                  @keydown.enter.prevent="onQtyEnter($event, (row as CountItem).materialSkuId)"
                />
                <span v-else>{{ row.countedQty == null ? '—' : formatQty(row.countedQty) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="差异" width="96" class-name="num" align="right">
              <template #default="{ row }">
                <template v-if="liveDiff(row as CountItem) !== null">
                  <span :class="{ gain: (liveDiff(row as CountItem) ?? 0) > 0, loss: (liveDiff(row as CountItem) ?? 0) < 0 }">
                    {{ (liveDiff(row as CountItem) ?? 0) > 0 ? '+' : '' }}{{ formatQty(liveDiff(row as CountItem)) }}
                  </span>
                </template>
                <span v-else class="dim">—</span>
              </template>
            </el-table-column>
            <el-table-column v-if="showAdjusted" label="已调整" width="100" class-name="num" align="right">
              <template #default="{ row }">{{ row.adjustedQty === null ? '—' : formatQty(row.adjustedQty) }}</template>
            </el-table-column>
            <el-table-column label="备注" min-width="140">
              <template #default="{ row }">
                <el-input v-if="editable" v-model="row.remark" size="small" maxlength="100" placeholder="差异原因" />
                <span v-else class="dim">{{ row.remark || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column v-if="editable" label="" width="72" align="right" fixed="right" :show-overflow-tooltip="false">
              <template #default="{ row }">
                <el-tooltip v-if="(row as CountItem).posted" content="这一行过过账，不能删" placement="top">
                  <span class="dim small">不能删</span>
                </el-tooltip>
                <el-button v-else link type="danger" size="small" @click="removeLine(row as CountItem)">删除</el-button>
              </template>
            </el-table-column>
        </el-table>

        <!-- 操作记录放正文：侧栏只有 300px，五列的表只看得到时间、操作人（走查 T-33e438） -->
        <section class="body-logs">
          <h3>操作记录</h3>
          <DocLogList ref="logRef" :load="loadLogs" :actions="COUNT_LOG_ACTION" :statuses="LOG_STATUSES" />
        </section>
      </div>

      <aside class="doc-aside">
        <section class="panel">
          <div class="panel-head">盘点单信息</div>
          <div class="panel-body">
            <dl class="doc-props">
              <dt>主体</dt>
              <dd>{{ detail.companyName }}</dd>
              <dt>仓库</dt>
              <dd>{{ detail.warehouseName }}</dd>
              <dt>用途</dt>
              <dd>{{ COUNT_PURPOSE_LABEL[detail.purpose] }}</dd>
              <dt>范围</dt>
              <dd>{{ detail.scopeText }}</dd>
              <dt>取账面数</dt>
              <dd class="num">{{ formatDateTime(detail.bookTime) }}</dd>
              <dt>盘点日期</dt>
              <dd>
                <el-date-picker v-if="editable" v-model="draftHead.countDate" size="small" type="date" value-format="YYYY-MM-DD" :clearable="false" style="width: 100%" />
                <span v-else class="num">{{ formatDate(detail.countDate) }}</span>
              </dd>
              <dt>盘点人</dt>
              <dd>
                <UserSelect v-if="editable" v-model="draftHead.counterId" :label="draftHead.counterName" />
                <span v-else>{{ detail.counterName }}</span>
              </dd>
              <dt>备注</dt>
              <dd>
                <el-input v-if="editable" v-model="draftHead.remark" size="small" maxlength="160" />
                <span v-else>{{ detail.remark || '—' }}</span>
              </dd>
              <dt>制单</dt>
              <dd>{{ detail.createByName ?? '—' }} · {{ formatDateTime(detail.createTime) }}</dd>
              <template v-if="detail.auditTime">
                <dt>审核</dt>
                <dd>{{ detail.auditByName ?? '—' }} · {{ formatDateTime(detail.auditTime) }}</dd>
              </template>
            </dl>
          </div>
        </section>

        <section class="panel">
          <div class="panel-head">附件</div>
          <div class="panel-body">
            <DocAttachments :load="loadFiles" :save="saveFiles" :disabled="!detail?.filesEditable" />
          </div>
        </section>
      </aside>
    </div>

    <DataPick v-model="skuPicking" kind="sku" :have="haveSkuIds" @pick="onPickedSkus" />

    <ImportDialog
      v-if="detail"
      v-model="importVisible"
      title="导回实盘数"
      :template-url="countApi.sheetUrl(id)"
      :import-url="countApi.importUrl(id)"
      :company-id="detail.companyId"
      @success="refresh"
    />
  </div>
</template>

<style scoped>
.body-logs {
  margin-top: 24px;
}

.body-logs h3 {
  margin: 0 0 8px;
  font-size: 14px;
  font-weight: 600;
}
.detail {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 310px;
  gap: 20px;
  align-items: start;
}

@media (max-width: 1180px) {
  .detail {
    grid-template-columns: 1fr;
  }
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.kw {
  width: 220px;
}

.fill-btn {
  margin-left: auto;
}

.small {
  font-size: 11.5px;
}

.gain {
  font-weight: 600;
  color: var(--lm-done-text);
}

.loss {
  font-weight: 600;
  color: var(--lm-danger-text);
}

:deep(.el-input-number--small) {
  width: 92px;
}
</style>
