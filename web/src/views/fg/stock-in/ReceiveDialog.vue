<script setup lang="ts">
import { computed, h, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { warehouseApi } from '@/api/basic'
import { fgDocApi as fgDocApiBase } from '@/api/fg'
import SkuMatrix from '@/components/SkuMatrix.vue'
import { reloadOnConflict, todayStr } from '@/components/doc/docUtils'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import type { WarehouseOption } from '@/types/basic'
import { PRODUCTION_KIND } from '@/types/production'
import type { FgDocDetail, FgFromReceiptReq, FgReceiptDraft, FgStyleOption } from '@/types/fg'
import { isFutureBusinessDay } from '@/utils/businessDate'
import { bindCompanyApi } from '@/utils/companyScope'
import { newClientAction, unknownActionResult } from '@/utils/clientAction'
import { formatDate, formatQty } from '@/utils/format'
import { ApiError } from '@/utils/request'
import { orNull } from '@/views/basic/common'
import { buildFillQtys, fgCells, fgColors, fgSizes, hasPositiveQty } from '../doc/fgMatrix'

/**
 * 回货入成品仓（docs/api/07 §1.3、§3.3）：
 *
 *   <ReceiveDialog v-model="visible" :receipt-id="row.receiptId" @created="onCreated" />      待入库点"入库"
 *   <ReceiveDialog v-model="visible" :editing-doc="detail" @saved="refresh" />                改回货入库的草稿
 *
 * - 一个颜色 × 尺码矩阵：格子默认还没入的良品、能改少（上限就是它，超了标红、后端 1004 拦），每格下面"良品 n · 已入 n"
 * - 只能"存草稿"：自己建的单不能自己审核过账，要别人审（甲方 11-21 答 Q10，后端 SelfAudit 也拦）；
 *   生成接口带 clientActionId，结果不确定时重试用原来的那一笔，不会入两次
 * - 改草稿只改单上已有的几格（改少、改日期、换仓）；要补别的 SKU，作废这张、再从"待入库"入一张
 */
const visible = defineModel<boolean>({ required: true })

const props = defineProps<{
  receiptId?: string | null
  editingDoc?: FgDocDetail | null
}>()

const emit = defineEmits<{
  created: [payload: { id: string; no: string }]
  saved: []
}>()

const router = useRouter()

const companyId = computed(() => props.editingDoc?.companyId ?? draft.value?.companyId)
const fgDocApi = bindCompanyApi(fgDocApiBase, () => companyId.value)

interface PendingReceiptEntry {
  request: FgFromReceiptReq
  draft: FgReceiptDraft
  warehouseId: string | null
  docDate: string
  remark: string
  qtys: Record<string, number>
}

const warehouses = ref<WarehouseOption[]>([])
const draft = ref<FgReceiptDraft | null>(null)
const loading = ref(false)
const initReady = ref(false)
const submitting = ref(false)
/** 按回货单 id 分桶，避免一张单超时后换另一张回货单串单 */
const pendingActions = ref<Record<string, PendingReceiptEntry>>({})
const uncertainKeys = ref<Record<string, boolean>>({})
const activeKey = computed(() => (props.editingDoc ? '' : (props.receiptId ?? '')))
const pendingAction = computed(() => (activeKey.value ? pendingActions.value[activeKey.value] : undefined))
const uncertain = computed(() => !!(activeKey.value && uncertainKeys.value[activeKey.value]))

const form = reactive({
  warehouseId: null as string | null,
  docDate: todayStr(),
  remark: '',
  /** 款式 SKU id → 这次入几件 */
  qtys: {} as Record<string, number>,
})
const guard = useUnsavedChanges(form, visible, {
  identity: () => {
    if (props.editingDoc) return `edit:${props.editingDoc.companyId}:${props.editingDoc.id}`
    if (props.receiptId && draft.value && draft.value.receiptId === props.receiptId) {
      return `receipt:${draft.value.companyId}:${draft.value.receiptId}`
    }
    return null
  },
  ready: () => initReady.value && !loading.value && (!!props.editingDoc || (!!props.receiptId && draft.value?.receiptId === props.receiptId)),
})
watch(
  visible,
  (on) => {
    if (!on) {
      initReady.value = false
      draft.value = null
    }
  },
  { flush: 'sync' },
)

/** 回货单上的 SKU：格子 id → 上限、小字 */
interface Line {
  /** 回货明细 id；改草稿时没有 */
  prdReceiptItemId: string | null
  max: number | null
  sub: string | null
}
const lines = computed(() => {
  const out = new Map<string, Line>()
  if (props.editingDoc) {
    for (const it of props.editingDoc.items) out.set(it.styleSkuId, { prdReceiptItemId: it.prdReceiptItemId, max: it.maxQty, sub: it.maxQty == null ? null : `最多 ${formatQty(it.maxQty)}` })
  } else if (draft.value) {
    for (const it of draft.value.items) {
      out.set(it.styleSkuId, { prdReceiptItemId: it.prdReceiptItemId, max: it.maxQty, sub: `良品 ${formatQty(it.goodQty)} · 已入 ${formatQty(it.stockedQty)}` })
    }
  }
  return out
})

const style = computed<FgStyleOption | null>(() => (props.editingDoc ? (props.editingDoc.styles[0] ?? null) : (draft.value?.style ?? null)))
/** 只有回货单上的格子能填 */
const cells = computed(() => (style.value ? fgCells(style.value, (id) => lines.value.has(id)) : []))
const maxOf = (id: string) => lines.value.get(id)?.max ?? null
const subOf = (id: string) => lines.value.get(id)?.sub ?? null
const total = computed(() => Object.values(form.qtys).reduce((sum, q) => sum + (q > 0 ? q : 0), 0))
const title = computed(() => (props.editingDoc ? `编辑 ${props.editingDoc.no}（回货入库）` : draft.value ? `回货入库 · ${draft.value.receiptNo}` : '回货入库'))

function clearQtys() {
  form.qtys = {}
}

async function fillRemainQtys() {
  if (!cells.value.length) return
  if (hasPositiveQty([form.qtys])) {
    const ok = await ElMessageBox.confirm('格子里已有数量，确定按待入数覆盖？', '按待入填', {
      confirmButtonText: '覆盖填入',
      cancelButtonText: '取消',
    }).then(() => true, () => false)
    if (!ok) return
  }
  form.qtys = buildFillQtys(cells.value.map((c) => c.id), (id) => maxOf(id) ?? 0)
}

function notifyCreated(id: string, no: string, qty: string) {
  const message = ElMessage.success({
    duration: 5000,
    message: h('span', [
      '建了成品入库单草稿 ',
      h(
        'a',
        {
          class: 'code',
          style: 'color: var(--lm-accent); cursor: pointer',
          onClick: () => {
            message.close()
            void router.push(`/fg-in/${id}`)
          },
        },
        no,
      ),
      `（${qty} 件），由别人审核过账`,
    ]),
  })
}

watch(visible, (on) => {
  if (!on) return
  if (props.editingDoc) {
    void init()
    return
  }
  const saved = pendingAction.value
  if (saved) {
    draft.value = saved.draft
    Object.assign(form, {
      warehouseId: saved.warehouseId,
      docDate: saved.docDate,
      remark: saved.remark,
      qtys: { ...saved.qtys },
    })
    if (!warehouses.value.length) void warehouseApi.options('PRODUCT').then((w) => { warehouses.value = w }).catch(() => {})
    guard.markSaved()
    initReady.value = true
    return
  }
  void init()
})

async function init() {
  initReady.value = false
  loading.value = true
  draft.value = null
  try {
    warehouses.value = await warehouseApi.options('PRODUCT')
    const d = props.editingDoc
    if (d) {
      Object.assign(form, {
        warehouseId: d.warehouseId,
        docDate: d.docDate,
        remark: d.remark ?? '',
        qtys: Object.fromEntries(d.items.map((it) => [it.styleSkuId, it.qty])),
      })
    } else if (props.receiptId) {
      const r = await fgDocApiBase.prefillFromReceipt(props.receiptId)
      draft.value = r
      Object.assign(form, {
        warehouseId: r.warehouseId,
        docDate: todayStr(),
        remark: '',
        qtys: Object.fromEntries(r.items.map((it) => [it.styleSkuId, it.maxQty])),
      })
    }
    guard.markSaved()
    initReady.value = true
  } catch (e) {
    visible.value = false
    throw e
  } finally {
    loading.value = false
  }
}

function check(): boolean {
  if (!form.warehouseId) return void ElMessage.warning('先选入仓'), false
  const over = cells.value.find((k) => (form.qtys[k.id] ?? 0) > (maxOf(k.id) ?? Infinity))
  if (over) {
    const color = style.value?.colors.find((c) => c.id === over.colorId)?.name ?? ''
    return void ElMessage.warning(`${color} ${over.sizeCode} 填多了：最多 ${formatQty(maxOf(over.id) ?? 0)} 件`), false
  }
  if (total.value <= 0) return void ElMessage.warning('一件都没填'), false
  return true
}

async function submit() {
  if (props.editingDoc) return save()
  if (pendingAction.value) return send(activeKey.value, pendingAction.value.request)
  const r = draft.value
  if (!r || !check()) return
  const request = newClientAction({
    post: false,
    docDate: form.docDate,
    warehouseId: form.warehouseId,
    remark: orNull(form.remark),
    items: r.items.map((it) => ({ prdReceiptItemId: it.prdReceiptItemId, qty: form.qtys[it.styleSkuId] ?? 0 })).filter((it) => it.qty > 0),
  })
  pendingActions.value[r.receiptId] = {
    request,
    draft: r,
    warehouseId: form.warehouseId,
    docDate: form.docDate,
    remark: form.remark,
    qtys: { ...form.qtys },
  }
  await send(r.receiptId, request)
}

async function send(receiptId: string, request: FgFromReceiptReq) {
  submitting.value = true
  try {
    const res = await fgDocApi.fromReceipt(receiptId, request)
    delete pendingActions.value[receiptId]
    delete uncertainKeys.value[receiptId]
    const qty = formatQty((request.items ?? []).reduce((sum, it) => sum + it.qty, 0))
    notifyCreated(res.id, res.no, qty)
    guard.markSaved()
    visible.value = false
    emit('created', { id: res.id, no: res.no })
  } catch (e) {
    const isUncertain = unknownActionResult(e instanceof ApiError ? e.code : undefined)
    if (isUncertain) {
      uncertainKeys.value[receiptId] = true
    } else {
      delete pendingActions.value[receiptId]
      delete uncertainKeys.value[receiptId]
    }
    if (!(e instanceof ApiError)) throw e
  } finally {
    submitting.value = false
  }
}

async function save() {
  const d = props.editingDoc
  if (!d || !check()) return
  submitting.value = true
  try {
    await fgDocApi.update(d.id, {
      version: d.version,
      warehouseId: form.warehouseId as string,
      docDate: form.docDate,
      reason: null,
      shipTo: null,
      logisticsNo: null,
      remark: orNull(form.remark),
      items: d.items.map((it) => ({ styleSkuId: it.styleSkuId, qty: form.qtys[it.styleSkuId] ?? 0, remark: it.remark })).filter((it) => it.qty > 0),
    })
    ElMessage.success(`${d.no} 已保存`)
    guard.markSaved()
    visible.value = false
    emit('saved')
  } catch (e) {
    if (!reloadOnConflict(e, () => { guard.markSaved(); visible.value = false; emit('saved') })) throw e
  } finally {
    submitting.value = false
  }
}

async function restart() {
  const key = activeKey.value
  if (!key) return
  try {
    await ElMessageBox.confirm('上一笔结果还没确认。先到「入库单」核对；确实还要再入一笔才继续，新的一笔可能把同一批货再入一次。', '重新入一笔', {
      confirmButtonText: '确认再入一笔',
      cancelButtonText: '保留原来那笔',
    })
    delete pendingActions.value[key]
    delete uncertainKeys.value[key]
    void init()
  } catch {
    /* 保留原请求 */
  }
}
</script>

<template>
  <el-dialog v-model="visible" :title="title" width="760px" :close-on-click-modal="false" :before-close="guard.beforeClose">
    <div v-loading="loading">
      <el-alert v-if="uncertain" type="warning" :closable="false" title="入库结果还没确认。重试用的是原来那一笔，不会重复入库。">
        <el-button link @click="restart">重新入一笔</el-button>
      </el-alert>

      <p v-if="draft" class="sub">
        <span class="code">{{ draft.prdOrderNo }}</span>
        <span class="dim">{{ PRODUCTION_KIND[draft.prdOrderKind].label }}</span>
        <span>{{ draft.factoryName }}</span>
        <span class="dim">回货 {{ formatDate(draft.receiptDate) }}</span>
      </p>
      <p v-else-if="editingDoc?.receipt" class="sub">
        <span class="code">{{ editingDoc.receipt.no }}</span>
        <span class="code">{{ editingDoc.receipt.prdOrderNo }}</span>
        <span>{{ editingDoc.receipt.factoryName }}</span>
      </p>

      <div :inert="!!pendingAction || submitting">
        <el-form label-position="top" class="form-grid three">
          <el-form-item label="入仓" required>
            <el-select v-model="form.warehouseId" filterable placeholder="选成品仓">
              <el-option v-for="w in warehouses" :key="w.id" :label="w.name" :value="w.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="日期">
            <el-date-picker v-model="form.docDate" type="date" value-format="YYYY-MM-DD" :disabled-date="isFutureBusinessDay" :clearable="false" />
          </el-form-item>
          <el-form-item label="备注">
            <el-input v-model="form.remark" maxlength="500" />
          </el-form-item>
        </el-form>

        <div v-if="style" class="style-line">
          <div class="style-left">
            <span class="code">{{ style.code }}</span>
            <span>{{ style.name }}</span>
            <span class="dim">这次入 {{ formatQty(total) }} 件</span>
          </div>
          <div class="style-acts">
            <button type="button" class="hdr-btn" @click="clearQtys">清空</button>
            <button type="button" class="hdr-btn primary" @click="fillRemainQtys">按待入填</button>
          </div>
        </div>
        <SkuMatrix v-if="style" v-model="form.qtys" :sizes="fgSizes(style, cells)" :colors="fgColors(style, cells)" :skus="cells" :max="maxOf" :sub="subOf" />
      </div>
    </div>

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <template v-if="editingDoc">
        <el-button type="primary" :loading="submitting" @click="save">保存</el-button>
      </template>
      <template v-else-if="uncertain">
        <el-button type="primary" :loading="submitting" @click="submit()">重试原来那笔</el-button>
      </template>
      <template v-else>
        <el-button type="primary" :loading="submitting" :disabled="loading" @click="submit()">存草稿</el-button>
      </template>
    </template>
  </el-dialog>
</template>

<style scoped>
.sub {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  margin: 0 0 12px;
  font-size: 13px;
}

.three {
  grid-template-columns: 1fr 1fr 2fr;
}

.three :deep(.el-select),
.three :deep(.el-date-editor) {
  width: 100%;
}

.style-line {
  display: flex;
  gap: 10px;
  align-items: center;
  justify-content: space-between;
  margin: 4px 0 8px;
  font-size: 13px;
}

.style-left,
.style-acts {
  display: flex;
  align-items: center;
  gap: 10px;
}

</style>
