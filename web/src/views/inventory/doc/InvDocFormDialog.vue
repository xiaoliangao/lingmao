<script setup lang="ts">
import { isFutureBusinessDay } from '@/utils/businessDate'
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { companyApi, warehouseApi } from '@/api/basic'
import { invDocApi as invDocApiBase, stockApi } from '@/api/inventory'
import DataPick, { type PickedRows } from '@/components/DataPick.vue'
import DictSelect from '@/components/DictSelect.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import { reloadOnConflict, todayStr } from '@/components/doc/docUtils'
import { planStockFillQtys } from '@/components/doc/invFill'
import { useDict } from '@/composables/useDict'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { useUserStore } from '@/stores/user'
import type { CompanyOption, MaterialPickRow, WarehouseOption } from '@/types/basic'
import { INV_DOC_TYPE, type InvDocDetail, type InvDocItemForm, type InvDocType } from '@/types/inventory'
import type { IssueOption } from '@/types/production'
import { formatMoney, formatQty } from '@/utils/format'
import { lineAmount as amountOf } from '@/utils/money'
import { orNull } from '@/views/basic/common'
import PickProductionDialog from './PickProductionDialog.vue'
import { bindCompanyApi } from '@/utils/companyScope'
import { useFieldAccess } from '@/composables/useFieldAccess'
import { inList, useLastChoices } from '@/utils/lastChoices'
import type { InvDocInitialDraft } from '../stock/stockHelpers'
const { canSeeCost } = useFieldAccess()
const invDocApi = bindCompanyApi(invDocApiBase, () => head.companyId)

/**
 * 手工新建、改草稿的入库单 / 出库单对话框（docs/api/04 §1.5、§3.2.3-3.2.4、§4）。
 *
 *   <InvDocFormDialog v-model="creating" doc-type="OTHER_IN" @saved="(id) => router.push(`/stock-in/${id}`)" />
 *   <InvDocFormDialog v-model="editing" :doc-type="d.docType" :editing-doc="d" @saved="refresh" />
 *   退料入库选了"源生产单"：发 from-production（生产单 id），调用方接着开 SourceInvDocDialog（走生成接口）
 *
 * - 出仓、入仓、往来、原因出不出、怎么填都看 INV_DOC_TYPE，不写 if (docType === …)
 * - 有出仓：选了出仓、加了行都取出仓库存，数量大于库存的标红"库存不够，审核会失败"，不拦保存
 * - 手建的单单价选填、显示金额；源单生成的草稿单价按源单算，不显示单价；领料草稿能改超领原因
 */
const visible = defineModel<boolean>({ required: true })
const user = useUserStore()

const props = defineProps<{
  docType: InvDocType
  editingDoc?: InvDocDetail | null
  initialDraft?: InvDocInitialDraft | null
}>()

const emit = defineEmits<{
  saved: [id: string]
  /** 退料入库选了源生产单：走生成接口 */
  fromProduction: [productionOrderId: string]
}>()

const units = useDict('unit')

let lineUid = 0
const nextLineUid = () => `l-${++lineUid}`

interface LineRow {
  uid: string
  /** 改草稿时原来的行：保存时带回，后端按它认行 */
  id: string | null
  /** 过过账的行（反审核回来的草稿）不能删 */
  posted: boolean
  sourceItemId: string | null
  materialSkuId: string
  skuCode: string
  materialName: string
  stockUnit: string
  purchaseUnit: string | null
  conversionFactor: number
  qty: number | null
  purchaseQty: number | null
  price?: number | null
  dyeLot: string
  rolls: number | null
  overReason: string
  remark: string
  fromStockQty: number | null
}

const companies = ref<CompanyOption[]>([])
const warehouses = ref<WarehouseOption[]>([])
const saving = ref(false)
const skuPicking = ref(false)
const prodPicking = ref(false)

const head = reactive({
  companyId: '1',
  docDate: todayStr(),
  fromWarehouseId: null as string | null,
  toWarehouseId: null as string | null,
  partnerId: null as string | null,
  partnerName: null as string | null,
  reason: '',
  supplierDeliveryNo: '',
  logisticsNo: '',
  remark: '',
})

const lines = ref<LineRow[]>([])
const initReady = ref(false)
const guard = useUnsavedChanges(() => ({ head, lines: lines.value }), visible, {
  identity: () => {
    if (props.editingDoc) return `edit:${props.editingDoc.companyId}:${props.editingDoc.id}`
    const draftPart = props.initialDraft
      ? `${props.initialDraft.fromWarehouseId ?? ''}:${props.initialDraft.items.map((i) => i.materialSkuId).sort().join(',')}`
      : ''
    return `new:${activeType.value}:${draftPart}`
  },
  ready: () => initReady.value,
})

const activeType = computed<InvDocType>(() => props.editingDoc?.docType ?? props.docType)
/** 新建时沿用上次建这种单据选的出仓、入仓（RFC 025 §2） */
const last = useLastChoices(() => `inv-doc:${activeType.value}`)
const meta = computed(() => INV_DOC_TYPE[activeType.value])
const isSourceDoc = computed(() => Boolean(props.editingDoc?.source))
const isProductionSourceDoc = computed(() => props.editingDoc?.source?.type === 'PRODUCTION_ORDER')
const fromLocked = computed(() => isProductionSourceDoc.value && (activeType.value === 'RETURN_IN' || activeType.value === 'CONSUME_OUT'))
const toLocked = computed(() => isProductionSourceDoc.value && activeType.value === 'ISSUE_OUT')
const isPurchaseDoc = computed(() => activeType.value === 'PURCHASE_IN' || activeType.value === 'PURCHASE_RETURN')
/** 退料入库新建时能挂源生产单（选了就走生成接口） */
const canPickSource = computed(() => !props.editingDoc && !props.initialDraft && meta.value.source === 'PRODUCTION_ORDER' && !meta.value.sourceRequired)
const showOverReason = computed(() => activeType.value === 'ISSUE_OUT' || activeType.value === 'CONSUME_OUT')
const canSplitLot = computed(() => activeType.value === 'PURCHASE_IN')
const showStockFill = computed(() => Boolean(meta.value.from) && !isPurchaseDoc.value)
/** 和后端存的一样到分（utils/money），浮点直接乘会差一分 */
const lineAmount = (l: LineRow) => amountOf(l.qty, l.price)
const lineStockQty = (l: LineRow) => (isPurchaseDoc.value ? (l.purchaseQty ?? 0) * l.conversionFactor : (l.qty ?? 0))
const short = (l: LineRow) => {
  if (l.fromStockQty === null) return false
  const totalNeed = lines.value.reduce((sum, row) => (row.materialSkuId === l.materialSkuId ? sum + lineStockQty(row) : sum), 0)
  return totalNeed > l.fromStockQty + 1e-6
}

function clearAllQty() {
  for (const row of lines.value) {
    if (isPurchaseDoc.value) row.purchaseQty = null
    else row.qty = null
  }
}

async function fillByStock() {
  if (!lines.value.length) return
  if (lines.value.some((r) => (r.qty ?? 0) > 0)) {
    const ok = await ElMessageBox.confirm('格子里已有数量，确定按出仓库存覆盖？', '按库存填', {
      confirmButtonText: '覆盖填入',
      cancelButtonText: '取消',
    }).then(() => true, () => false)
    if (!ok) return
  }
  const planned = planStockFillQtys(lines.value)
  let filled = 0
  lines.value.forEach((row, i) => {
    row.qty = planned[i] ?? null
    if (row.qty != null && row.qty > 0) filled++
  })
  if (!filled) ElMessage.info('出仓没有可用库存')
}

function splitLot(row: LineRow) {
  const idx = lines.value.indexOf(row)
  if (idx < 0) return
  lines.value.splice(idx + 1, 0, {
    ...row,
    uid: nextLineUid(),
    id: null,
    posted: false,
    qty: null,
    purchaseQty: null,
    dyeLot: '',
    rolls: null,
    overReason: '',
    remark: '',
  })
}

const fromOptions = computed(() => {
  const allowed = meta.value.from
  if (!allowed) return []
  return warehouses.value.filter((w) => allowed.includes(w.type))
})

const toOptions = computed(() => {
  const allowed = meta.value.to
  if (!allowed) return []
  if (activeType.value === 'TRANSFER' && head.fromWarehouseId) {
    const fromWh = warehouses.value.find((w) => w.id === head.fromWarehouseId)
    if (fromWh) {
      return warehouses.value.filter((w) => w.type === fromWh.type && w.id !== fromWh.id)
    }
  }
  return warehouses.value.filter((w) => allowed.includes(w.type))
})

async function refreshStocks() {
  if (!head.fromWarehouseId || !lines.value.length) return
  const whId = head.fromWarehouseId
  try {
    const skuIds = [...new Set(lines.value.map((l) => l.materialSkuId))]
    const list = await stockApi.qty(whId, skuIds, { silent: true })
    // 等返回的时候又换了仓：只认最后选的
    if (whId !== head.fromWarehouseId) return
    const map = new Map(list.map((x) => [x.materialSkuId, x.qty]))
    lines.value.forEach((l) => {
      l.fromStockQty = map.get(l.materialSkuId) ?? 0
    })
  } catch {
    // 只是参考：取不到写"—"，不影响填单
    lines.value.forEach((l) => {
      l.fromStockQty = null
    })
  }
}

function onPickedProduction(order: IssueOption) {
  guard.markSaved()
  visible.value = false
  emit('fromProduction', order.id)
}

async function init() {
  if (!visible.value) return
  initReady.value = false
  const [comps, whs] = await Promise.all([companyApi.options(), warehouseApi.options()])
  companies.value = comps
  warehouses.value = whs

  const d = props.editingDoc
  if (d) {
    Object.assign(head, {
      companyId: d.companyId,
      docDate: d.docDate,
      fromWarehouseId: d.fromWarehouseId,
      toWarehouseId: d.toWarehouseId,
      partnerId: d.partnerId,
      partnerName: d.partnerName,
      reason: d.reason ?? '',
      supplierDeliveryNo: d.supplierDeliveryNo ?? '',
      logisticsNo: d.logisticsNo ?? '',
      remark: d.remark ?? '',
    })
    lines.value = d.items.map((it) => ({
      uid: nextLineUid(),
      id: it.id,
      posted: it.posted,
      sourceItemId: it.sourceItemId,
      materialSkuId: it.materialSkuId,
      skuCode: it.skuCode,
      materialName: [it.materialName, it.colorName, it.spec].filter(Boolean).join(' '),
      stockUnit: it.stockUnit,
      purchaseUnit: it.purchaseUnit,
      conversionFactor: it.conversionFactor ?? 1,
      qty: it.qty,
      purchaseQty: it.purchaseQty,
      price: it.price,
      dyeLot: it.dyeLot ?? '',
      rolls: it.rolls,
      overReason: it.overReason ?? '',
      remark: it.remark ?? '',
      fromStockQty: null,
    }))
  } else {
    const preset = props.initialDraft
    const presetFrom = preset && fromOptions.value.some((w) => w.id === preset.fromWarehouseId) ? preset.fromWarehouseId : null
    Object.assign(head, {
      // 默认我的默认主体；没有就先放第一个（下拉里能换）
      companyId: user.defaultCompanyId ?? comps[0]?.id ?? 1,
      docDate: todayStr(),
      fromWarehouseId: presetFrom ?? fromOptions.value[0]?.id ?? null,
      toWarehouseId: null,
      partnerId: null,
      partnerName: null,
      reason: '',
      supplierDeliveryNo: '',
      logisticsNo: '',
      remark: '',
    })
    head.toWarehouseId = toOptions.value[0]?.id ?? null
    await last.restore(head, {
      ...(!presetFrom && meta.value.from ? { fromWarehouseId: inList(() => fromOptions.value.map((w) => w.id)) } : {}),
      ...(meta.value.to ? { toWarehouseId: inList(() => toOptions.value.filter((w) => w.id !== head.fromWarehouseId).map((w) => w.id)) } : {}),
    })
    if (activeType.value === 'RETURN_IN' && head.fromWarehouseId) {
      const hit = warehouses.value.find((w) => w.id === head.fromWarehouseId)
      if (hit?.factoryId) head.partnerId = hit.factoryId
    }
    if (activeType.value === 'TRANSFER' && head.toWarehouseId && !toOptions.value.some((w) => w.id === head.toWarehouseId)) {
      head.toWarehouseId = toOptions.value[0]?.id ?? null
    }
    lines.value = (preset?.items ?? []).map((it) => ({
      uid: nextLineUid(),
      id: null,
      posted: false,
      sourceItemId: null,
      materialSkuId: it.materialSkuId,
      skuCode: it.skuCode,
      materialName: [it.materialName, it.colorName, it.spec].filter(Boolean).join(' '),
      stockUnit: it.stockUnit,
      purchaseUnit: null,
      conversionFactor: 1,
      qty: null,
      purchaseQty: null,
      price: null,
      dyeLot: '',
      rolls: null,
      overReason: '',
      remark: '',
      fromStockQty: it.fromStockQty ?? null,
    }))
  }
  await refreshStocks()
  guard.markSaved()
  initReady.value = true
}

watch(
  visible,
  (on) => {
    if (!on) initReady.value = false
  },
  { flush: 'sync' },
)

watch(visible, (on) => {
  if (on) void init()
})

watch(
  () => head.fromWarehouseId,
  (whId) => {
    if (!visible.value) return
    if (activeType.value === 'RETURN_IN' && whId) {
      const hit = warehouses.value.find((w) => w.id === whId)
      if (hit?.factoryId) head.partnerId = hit.factoryId
    }
    if (activeType.value === 'TRANSFER' && head.toWarehouseId && !toOptions.value.some((w) => w.id === head.toWarehouseId)) {
      head.toWarehouseId = null
    }
    void refreshStocks()
  },
)

async function onPickedSkus(rows: PickedRows) {
  for (const r of rows as MaterialPickRow[]) {
    lines.value.push({
      uid: nextLineUid(),
      id: null,
      posted: false,
      sourceItemId: null,
      materialSkuId: r.skuId,
      skuCode: r.skuCode,
      materialName: [r.materialName, r.colorName, r.spec].filter(Boolean).join(' '),
      stockUnit: r.stockUnit,
      purchaseUnit: r.purchaseUnit,
      conversionFactor: r.conversionFactor || 1,
      // 数量不替人填
      qty: null,
      purchaseQty: null,
      price: r.price,
      dyeLot: '',
      rolls: null,
      overReason: '',
      remark: '',
      fromStockQty: null,
    })
  }
  await refreshStocks()
}

function disableFuture(d: Date) {
  return isFutureBusinessDay(d)
}

async function save() {
  if (meta.value.from && !head.fromWarehouseId) return void ElMessage.warning('先选出仓')
  if (meta.value.to && !head.toWarehouseId) return void ElMessage.warning('先选入仓')
  if (activeType.value === 'TRANSFER' && head.fromWarehouseId === head.toWarehouseId) return void ElMessage.warning('调拨的出仓、入仓不能是同一个')
  if (meta.value.reasonDict && !head.reason) return void ElMessage.warning('先选原因')
  // 耗料核销可以一种料都不扣，但要在原因里写为什么（RFC 015 §3）
  if (!lines.value.length && activeType.value !== 'CONSUME_OUT') return void ElMessage.warning('至少加一行物料')
  if (!lines.value.length && !head.reason?.trim()) return void ElMessage.warning('一种料都不扣的话，在原因里写为什么')
  const noQty = lines.value.findIndex((l) => !(isPurchaseDoc.value ? l.purchaseQty : l.qty))
  if (noQty >= 0) return void ElMessage.warning(`第 ${noQty + 1} 行没填数量`)

  const items: InvDocItemForm[] = lines.value.map((l) => ({
    id: l.id,
    sourceItemId: l.sourceItemId,
    materialSkuId: l.materialSkuId,
    qty: isPurchaseDoc.value ? null : l.qty,
    purchaseQty: isPurchaseDoc.value ? l.purchaseQty : null,
    price: isSourceDoc.value ? null : l.price,
    dyeLot: orNull(l.dyeLot),
    rolls: l.rolls,
    overReason: orNull(l.overReason),
    remark: orNull(l.remark),
  }))

  const baseBody = {
    companyId: head.companyId,
    docDate: head.docDate,
    fromWarehouseId: head.fromWarehouseId,
    toWarehouseId: head.toWarehouseId,
    partnerId: head.partnerId,
    reason: orNull(head.reason),
    supplierDeliveryNo: orNull(head.supplierDeliveryNo),
    logisticsNo: orNull(head.logisticsNo),
    remark: orNull(head.remark),
    items,
  }

  saving.value = true
  try {
    if (props.editingDoc) {
      await invDocApi.update(props.editingDoc.id, { ...baseBody, version: props.editingDoc.version })
      ElMessage.success(`${props.editingDoc.no} 已保存`)
      guard.markSaved()
      visible.value = false
      emit('saved', props.editingDoc.id)
    } else {
      const created = await invDocApi.create({ ...baseBody, docType: activeType.value })
      last.save(head, ['fromWarehouseId', 'toWarehouseId'])
      ElMessage.success(`${created.no} 草稿存好了，核对后审核过账`)
      guard.markSaved()
      visible.value = false
      emit('saved', created.id)
    }
  } catch (e) {
    // 别人先存了（1002）：问载不载最新，载就关掉对话框、详情重取（走查 T-33e438：原来困在旧版本里，再存还是 1002）
    if (!reloadOnConflict(e, () => { guard.markSaved(); visible.value = false; if (props.editingDoc) emit('saved', props.editingDoc.id) })) throw e
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="editingDoc ? `编辑 ${editingDoc.no}（${meta.label}）` : `新建${meta.label}`"
    width="900px"
    :close-on-click-modal="false"
    :before-close="guard.beforeClose"
  >
    <el-form label-position="top" class="head-grid">
      <el-form-item label="主体">
        <el-select v-model="head.companyId" filterable :disabled="isSourceDoc">
          <el-option v-for="c in companies" :key="c.id" :label="c.shortName" :value="c.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="日期">
        <el-date-picker v-model="head.docDate" type="date" value-format="YYYY-MM-DD" :disabled-date="disableFuture" :clearable="false" />
      </el-form-item>
      <el-form-item v-if="meta.from" label="出仓">
        <el-select v-model="head.fromWarehouseId" filterable :disabled="fromLocked">
          <el-option v-for="w in fromOptions" :key="w.id" :label="w.name" :value="w.id" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="meta.to" label="入仓">
        <el-select v-model="head.toWarehouseId" filterable :disabled="toLocked">
          <el-option v-for="w in toOptions" :key="w.id" :label="w.name" :value="w.id" />
        </el-select>
      </el-form-item>

      <el-form-item v-if="canPickSource" label="源生产单">
        <el-button @click="prodPicking = true">选生产单</el-button>
      </el-form-item>
      <el-form-item v-if="meta.partner === 'FACTORY' && !isSourceDoc" label="往来加工厂">
        <SupplierSelect v-model="head.partnerId" :category="['GARMENT', 'PROCESSOR']" :label="head.partnerName" clearable />
      </el-form-item>

      <el-form-item v-if="meta.reasonDict" label="原因" required>
        <DictSelect v-model="head.reason" :type="meta.reasonDict" />
      </el-form-item>
      <el-form-item v-else-if="activeType !== 'PURCHASE_IN'" label="原因">
        <el-input v-model="head.reason" maxlength="100" />
      </el-form-item>

      <!-- 采购入库的送货单号（以后对账按它认）：批量入库建的草稿在这里补、改（走查 T-33e438） -->
      <el-form-item v-if="activeType === 'PURCHASE_IN'" label="送货单号">
        <el-input v-model="head.supplierDeliveryNo" maxlength="64" />
      </el-form-item>
      <el-form-item label="物流单号">
        <el-input v-model="head.logisticsNo" maxlength="60" />
      </el-form-item>
      <el-form-item label="备注" class="span-2">
        <el-input v-model="head.remark" maxlength="160" />
      </el-form-item>
    </el-form>

    <div class="line-bar">
      <span class="dim">同一种料不同缸号分几行填</span>
      <el-button v-if="!isSourceDoc" size="small" icon="Plus" @click="skuPicking = true">从物料库选</el-button>
    </div>

    <el-table :data="lines" row-key="uid" max-height="380" empty-text="还没有物料：点「从物料库选」">
      <el-table-column label="物料" min-width="200">
        <template #default="{ row }">
          <div class="sku-cell">
            <span class="code">{{ row.skuCode }}</span>
            <span class="dim">{{ row.materialName }}</span>
          </div>
        </template>
      </el-table-column>

      <el-table-column v-if="meta.from" label="出仓库存" width="110" class-name="num" align="right">
        <template #default="{ row }">
          <span :class="{ danger: short(row as LineRow) }">{{ row.fromStockQty === null ? '—' : formatQty(row.fromStockQty) }}</span>
          <div v-if="short(row as LineRow)" class="danger small">库存不够，审核会失败</div>
        </template>
      </el-table-column>

      <el-table-column :width="showStockFill ? 210 : 168" class-name="num" align="right" :show-overflow-tooltip="false">
        <template #header>
          <div class="qty-head">
            <span>数量</span>
            <button v-if="lines.length" type="button" class="hdr-btn" @click="clearAllQty">清空</button>
            <button v-if="showStockFill && lines.length" type="button" class="hdr-btn primary" @click="fillByStock">按库存填</button>
          </div>
        </template>
        <template #default="{ row }">
          <div class="qty-box">
            <el-input-number
              v-if="isPurchaseDoc"
              v-model="row.purchaseQty"
              size="small"
              :min="0.001"
              :precision="3"
              :controls="false"
              :value-on-clear="null"
            />
            <el-input-number v-else v-model="row.qty" size="small" :min="0.001" :precision="3" :controls="false" :value-on-clear="null" />
            <span class="qty-unit">{{ units.labelOf(isPurchaseDoc ? (row.purchaseUnit ?? row.stockUnit) : row.stockUnit) }}</span>
          </div>
        </template>
      </el-table-column>

      <el-table-column v-if="canSeeCost && (!isSourceDoc)" label="单价" width="104" class-name="num" align="right">
        <template #default="{ row }">
          <el-input-number v-model="row.price" size="small" :min="0" :precision="4" :controls="false" :value-on-clear="null" placeholder="选填" />
        </template>
      </el-table-column>
      <el-table-column v-if="canSeeCost && (!isSourceDoc)" label="金额" width="96" class-name="num" align="right">
        <template #default="{ row }">{{ lineAmount(row as LineRow) === null ? '—' : formatMoney(lineAmount(row as LineRow) ?? 0) }}</template>
      </el-table-column>

      <el-table-column label="缸号 / 卷数" width="160">
        <template #default="{ row }">
          <div class="lot-row">
            <el-input v-model="row.dyeLot" size="small" placeholder="缸号" />
            <el-input-number v-model="row.rolls" size="small" :min="0" :precision="0" :controls="false" placeholder="卷" class="rolls" />
          </div>
        </template>
      </el-table-column>

      <el-table-column v-if="showOverReason" :label="activeType === 'CONSUME_OUT' ? '超耗原因' : '超领原因'" width="130">
        <template #default="{ row }">
          <el-input v-model="row.overReason" size="small" maxlength="100" placeholder="领多了才填" />
        </template>
      </el-table-column>

      <el-table-column label="备注" width="130">
        <template #default="{ row }">
          <el-input v-model="row.remark" size="small" maxlength="100" />
        </template>
      </el-table-column>

      <el-table-column label="操作" :width="canSplitLot ? 108 : 64" align="right" :show-overflow-tooltip="false">
        <template #default="{ row, $index }">
          <el-button v-if="canSplitLot" link type="primary" size="small" @click="splitLot(row as LineRow)">拆缸号</el-button>
          <el-tooltip v-if="(row as LineRow).posted" content="这一行过过账，不能删，数量能改" placement="top">
            <span class="dim small">不能删</span>
          </el-tooltip>
          <el-button v-else link type="danger" size="small" @click="lines.splice($index, 1)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">{{ editingDoc ? '保存' : '存草稿' }}</el-button>
    </template>
  </el-dialog>

  <DataPick v-model="skuPicking" kind="sku" @pick="onPickedSkus" />
  <PickProductionDialog v-if="canPickSource" v-model="prodPicking" returnable @pick="onPickedProduction" />
</template>

<style scoped>
.head-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 0 14px;
}

.head-grid .span-2 {
  grid-column: span 2;
}

.head-grid :deep(.el-select),
.head-grid :deep(.el-date-editor) {
  width: 100%;
}

.line-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
  font-size: 12.5px;
}

.sku-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.qty-box {
  display: inline-flex;
  align-items: center;
}

.qty-head {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  gap: 6px;
  white-space: nowrap;
}

.qty-box :deep(.el-input-number--small) {
  width: 88px;
}

.lot-row {
  display: flex;
  gap: 6px;
}

.lot-row .rolls {
  width: 56px;
  flex: none;
}

.danger {
  color: var(--lm-danger-text);
}

.small {
  font-size: 11.5px;
}

@media (max-width: 820px) {
  .head-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
/* 表头里的小一号 */
.hdr-btn {
  font-size: 11.5px;
}
</style>
