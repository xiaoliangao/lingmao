<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { materialApi } from '@/api/basic'
import { techPackApi } from '@/api/techpack'
import DataPick, { type PickedRows } from '@/components/DataPick.vue'
import BomPartSelect from './BomPartSelect.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import { useDict } from '@/composables/useDict'
import { useLatestRequest } from '@/composables/useLatestRequest'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { MATERIAL_SOURCE_LABEL, type ColorOption, type MaterialGroupPickRow, type MaterialSku, type MaterialSource } from '@/types/basic'
import {
  BOM_SKU_MODE,
  BOM_SKU_MODE_HINT,
  BOM_USAGE_MODE,
  type BomDefault,
  type BomItem,
  type BomItemForm,
  type BomSkuForm,
  type BomSkuMode,
  type BomUsageMode,
} from '@/types/techpack'
import { formatPrice } from '@/utils/format'
import { orNull } from '@/views/basic/common'
import { useFieldAccess } from '@/composables/useFieldAccess'
import { useBomOwner, type BomOwner } from './bomOwner'
import { applyRangeSelection, distinctEnabledSpecs, formatSpecSwapSummary, planSpecSwap } from './bomSizeSku'
const { canSeeCost } = useFieldAccess()

/**
 * 改物料清单的一行（docs/api/01 §4.4，原型 BomRowForm）：物料、配料方式和配料、用量方式和用量、损耗、来源、供应商、单价、含税含运、备注。
 * 一次加几种物料走资料包页签的"从物料库选"；每块下面的"+ 加一行"打开这里的加一行（editingRow 为 null、带 owner）：
 * 和改一行同一套界面，部位、物料、配料、用量一次填好（用户 12-06 定，替掉原来只能搜编码的小搜索框）。
 *
 *   <BomRowDialog v-model="editing" :pack-id :sizes :base-size :colors :editing-row="row" @save="replaceRow" />
 *
 * 默认值（01 §3.9）：换物料时整套覆盖（单位、供应商、损耗、来源、单价、含税含运、各 SKU 的单价）；
 * 换供应商、换配料的 SKU 只覆盖单价那几项（单价、价格来源、含税含运、各 SKU 的单价），用户改过的用量、损耗、来源、备注不动。
 * 配料的 SKU 下拉是这个物料的 SKU（materialApi.get），只列启用的；已经配了的停用 SKU 照样显示、标红
 */
export interface BomDraftRow extends BomItemForm {
  materialCode: string
  materialName: string
  materialType: string
  unit: string
  supplierName: string | null
  /** 配料 SKU id → 显示用的码、颜色、规格、状态（页签上的表格要显示，不用再查） */
  skuInfo: Record<string, { code: string; colorId: string | null; colorName: string | null; colorHex: string | null; spec: string | null; status: number }>
}

const visible = defineModel<boolean>({ required: true })

const props = defineProps<{
  packId: string
  sizes: string[]
  baseSize: string
  colors: ColorOption[]
  /** 改哪一行；null = 加一行 */
  editingRow: BomItem | null
  /** 加一行时从哪一块点进来的：选物料只列这一块的物料类型；不传按能填的块列 */
  owner?: BomOwner | null
}>()

const emit = defineEmits<{
  save: [row: BomDraftRow]
}>()

const units = useDict('unit')

const form = reactive({
  part: '',
  materialId: '',
  materialCode: '',
  materialName: '',
  materialType: '',
  unit: '',
  skuMode: 'FIXED' as BomSkuMode,
  usageMode: 'UNIFORM' as BomUsageMode,
  usageQty: null as number | null,
  sizeUsages: {} as Record<string, number>,
  lossPct: 0,
  source: 'PURCHASE' as MaterialSource,
  supplierId: null as string | null,
  supplierName: null as string | null,
  refPrice: null as number | null | undefined,
  priceSourceId: null as string | null,
  priceTaxIncluded: true as boolean | undefined,
  priceFreightIncluded: true as boolean | undefined,
  remark: '',
})

/** 配料：格子（'FIXED' | 'C:款色' | 'S:尺码' | 'CS:款色:尺码'）→ 选的物料 SKU 和它单独的单价（null = 用行上的） */
const skuMap = reactive<Record<string, { materialSkuId: string; refPrice?: number | null }>>({})
const guard = useUnsavedChanges(() => ({ form, skuMap }), visible, {
  identity: () =>
    props.editingRow
      ? `${props.packId}:edit:${props.editingRow.id}`
      : `${props.packId}:new:${props.owner ?? ''}`,
})

/** 这个物料的 SKU（配料下拉） */
const materialSkus = ref<MaterialSku[]>([])
/** 上次取到的默认值：单价旁边提示"合 xx 元/采购单位"用 */
const lastDefault = ref<BomDefault | null>(null)
const picking = ref(false)
/** 只能填一块的人只列这一块的物料类型（RFC 012 §3.2） */
const { pickParams: ownPickParams, pickParamsFor } = useBomOwner()
const pickParams = computed(() => (!props.editingRow && props.owner ? pickParamsFor(props.owner) : ownPickParams.value))

/** 客供只在 TRADE 开时有，一期按关（01 §4.4） */
const SOURCE_OPTIONS = (Object.keys(MATERIAL_SOURCE_LABEL) as MaterialSource[]).filter((s) => s !== 'CUSTOMER_SUPPLIED')

function keyOf(colorId: string | null, sizeCode: string | null): string {
  if (colorId != null && sizeCode != null) return `CS:${colorId}:${sizeCode}`
  if (colorId != null) return `C:${colorId}`
  if (sizeCode != null) return `S:${sizeCode}`
  return 'FIXED'
}

/** 配料方式要填的格子 */
const slots = computed(() => {
  if (form.skuMode === 'FIXED') return [{ key: 'FIXED', label: '全部颜色、尺码', colorId: null, sizeCode: null }]
  if (form.skuMode === 'BY_COLOR') {
    return props.colors.map((c) => ({ key: keyOf(c.id, null), label: c.name, colorId: c.id as string | null, sizeCode: null as string | null }))
  }
  if (form.skuMode === 'BY_SIZE') {
    return props.sizes.map((sz) => ({ key: keyOf(null, sz), label: sz, colorId: null as string | null, sizeCode: sz as string | null }))
  }
  return props.colors.flatMap((c) =>
    props.sizes.map((sz) => ({ key: keyOf(c.id, sz), label: `${c.name} · ${sz}`, colorId: c.id as string | null, sizeCode: sz as string | null })),
  )
})

const skuLabel = (s: MaterialSku) => [s.code, s.colorName, s.spec].filter(Boolean).join(' ')
/** 用量"分码" + 配料"随尺码"：配料和各码用量合成一张按尺码的表（RFC 028 #12） */
const mergedSizeMode = computed(() => form.usageMode === 'BY_SIZE' && form.skuMode === 'BY_SIZE')
/** 配料"随款色和尺码"：一码一行、一色一列的表；用量分码时合并用量列（RFC 028 #14） */
const colorSizeMode = computed(() => form.skuMode === 'BY_COLOR_SIZE')
/** 固定或随款色、已选物料且款式有尺码时，配料区下方给"各码配不同规格"入口（RFC 028 #14） */
const canSplitBySize = computed(
  () => Boolean(form.materialId) && props.sizes.length > 0 && (form.skuMode === 'FIXED' || form.skuMode === 'BY_COLOR'),
)
const sizeSlots = computed(() => props.sizes.map((sz) => ({ key: keyOf(null, sz), sizeCode: sz })))
const showSizeSkuPrice = computed(() => canSeeCost.value && sizeSlots.value.some((s) => skuMap[s.key]?.refPrice != null))
const showColorSizeCheck = computed(() => Boolean(form.materialId) && props.sizes.length > 0 && props.colors.length > 0)
/** 按尺码行的勾选（随尺码、随款色和尺码共用，支持按住 Shift 连选，RFC 028 #4、#14） */
const checkedSizes = ref<string[]>([])
const lastCheckedSize = ref<string | null>(null)
const batchSkuId = ref<string | null>(null)
const batchSpec = ref<string | null>(null)
const allSizesChecked = computed(() => props.sizes.length > 0 && props.sizes.every((sz) => checkedSizes.value.includes(sz)))
const someSizesChecked = computed(() => checkedSizes.value.length > 0 && !allSizesChecked.value)
watch(
  () => props.sizes,
  (sizes) => {
    const allowed = new Set(sizes)
    const kept = checkedSizes.value.filter((sz) => allowed.has(sz))
    if (kept.length !== checkedSizes.value.length) checkedSizes.value = kept
    if (lastCheckedSize.value != null && !allowed.has(lastCheckedSize.value)) lastCheckedSize.value = null
  },
)

let pendingShift = false
let sawShiftTrigger = false
function captureShift(event: MouseEvent | KeyboardEvent) {
  if (event.type === 'keydown' && (event as KeyboardEvent).key !== ' ') return
  if (event.type === 'mousedown' || event.type === 'keydown') {
    pendingShift = event.shiftKey
    sawShiftTrigger = true
  } else if (event.type === 'click') {
    // 点 <label> 时浏览器会再合成一次落到 <input> 的 click，其 shiftKey 常是 false；不让它冲掉刚才记下的值
    if (event.shiftKey) {
      pendingShift = true
      sawShiftTrigger = true
    } else if (!sawShiftTrigger) {
      pendingShift = false
    }
  }
}
function consumeShiftKey(): boolean {
  const shift = pendingShift
  pendingShift = false
  sawShiftTrigger = false
  return shift
}
function clearSelectionState() {
  checkedSizes.value = []
  lastCheckedSize.value = null
  batchSkuId.value = null
  batchSpec.value = null
  pendingShift = false
  sawShiftTrigger = false
}
function toggleAllSizes(checked: boolean | string | number) {
  checkedSizes.value = checked ? [...props.sizes] : []
  lastCheckedSize.value = null
}
function toggleSize(sizeCode: string, checked: boolean | string | number) {
  const shift = consumeShiftKey()
  const next = applyRangeSelection(
    props.sizes,
    checkedSizes.value,
    sizeCode,
    Boolean(checked),
    lastCheckedSize.value,
    shift,
  )
  checkedSizes.value = next.selected
  lastCheckedSize.value = next.anchor
}
/** 下拉的选项：启用的 SKU，加上已经配了的停用 SKU（照样显示、标红） */
const skuOptions = computed(() => {
  const used = new Set(Object.values(skuMap).map((v) => v.materialSkuId))
  return materialSkus.value.filter((s) => s.status === 1 || used.has(s.id))
})
const enabledSkuOptions = computed(() => materialSkus.value.filter((s) => s.status === 1))
const specOptions = computed(() => distinctEnabledSpecs(materialSkus.value))
const canBatchSwapSpec = computed(() => specOptions.value.length >= 2)
const skuOf = (id: string | undefined) => materialSkus.value.find((s) => s.id === id)

const skuRequest = useLatestRequest()
async function loadMaterialSkus(materialId: string) {
  const read = skuRequest.begin()
  if (!materialId) {
    materialSkus.value = []
    return
  }
  try {
    const detail = await read.run(() => materialApi.get(materialId))
    if (!read.current()) return
    materialSkus.value = detail.skus
  } catch {
    if (read.current()) materialSkus.value = []
  }
}

function resetFromProps() {
  Object.keys(skuMap).forEach((k) => delete skuMap[k])
  clearSelectionState()
  materialSkus.value = []
  skuRequest.cancel()
  lastDefault.value = null
  const r = props.editingRow
  if (r) {
    Object.assign(form, {
      part: r.part,
      materialId: r.materialId,
      materialCode: r.materialCode,
      materialName: r.materialName,
      materialType: r.materialType,
      unit: r.unit,
      skuMode: r.skuMode,
      usageMode: r.usageMode,
      usageQty: r.usageQty,
      sizeUsages: { ...r.sizeUsages },
      lossPct: r.lossPct,
      source: r.source,
      supplierId: r.supplierId,
      supplierName: r.supplierName,
      refPrice: r.refPrice,
      priceSourceId: r.priceSourceId,
      priceTaxIncluded: r.priceTaxIncluded,
      priceFreightIncluded: r.priceFreightIncluded,
      remark: r.remark ?? '',
    })
    for (const sk of r.skus) skuMap[keyOf(sk.colorId, sk.sizeCode)] = { materialSkuId: sk.materialSkuId, refPrice: sk.refPrice }
    void loadMaterialSkus(r.materialId)
  } else {
    Object.assign(form, {
      part: '',
      materialId: '',
      materialCode: '',
      materialName: '',
      materialType: '',
      unit: '',
      skuMode: 'FIXED',
      usageMode: 'UNIFORM',
      usageQty: null,
      sizeUsages: {},
      lossPct: 0,
      source: 'PURCHASE',
      supplierId: null,
      supplierName: null,
      refPrice: null,
      priceSourceId: null,
      priceTaxIncluded: true,
      priceFreightIncluded: true,
      remark: '',
    })
  }
  guard.markSaved()
}

watch(visible, (on) => {
  if (on) resetFromProps()
})

/** 问后端这一行的默认值。full：换物料，整套覆盖；否则（换供应商、换 SKU）只覆盖单价那几项 */
async function applyDefaults(full: boolean) {
  if (!form.materialId) return
  const skuIds = [...new Set(Object.values(skuMap).map((v) => v.materialSkuId))]
  const [def] = await techPackApi.bomDefaults(props.packId, [{ materialId: form.materialId, supplierId: form.supplierId, skuIds }])
  if (!def) return
  lastDefault.value = def
  if (full) {
    form.unit = def.unit
    form.lossPct = def.lossPct
    form.source = def.source
    if (!form.supplierId) form.supplierId = def.supplierId
  }
  // 供应商的名字以后端为准（换了供应商、带出默认供应商都在这里同步）
  if (form.supplierId === def.supplierId) form.supplierName = def.supplierName
  form.refPrice = def.refPrice
  form.priceSourceId = def.priceSourceId
  form.priceTaxIncluded = def.priceTaxIncluded
  form.priceFreightIncluded = def.priceFreightIncluded
  // 和行上一样的不在 skuPrices 里：没列到的配料用行上的价（null）
  const prices = new Map((def.skuPrices ?? []).map((p) => [p.materialSkuId, p.refPrice]))
  for (const entry of Object.values(skuMap)) entry.refPrice = prices.get(entry.materialSkuId) ?? null
}

/** 换了配色方式：随款色的按颜色自动配上（物料 SKU 的颜色和款色是同一张颜色表），配不上的空着 */
function autoMatch() {
  if (form.skuMode !== 'BY_COLOR' && form.skuMode !== 'BY_COLOR_SIZE') return
  for (const slot of slots.value) {
    if (skuMap[slot.key] || slot.colorId == null) continue
    const hit = materialSkus.value.find((s) => s.status === 1 && s.colorId === slot.colorId)
    if (hit) skuMap[slot.key] = { materialSkuId: hit.id, refPrice: null }
  }
}

function pruneSkuMap() {
  const keep = new Set(slots.value.map((s) => s.key))
  Object.keys(skuMap).forEach((k) => {
    if (!keep.has(k)) delete skuMap[k]
  })
}

function onSkuModeChange() {
  // 换了方式，不属于新方式的格子去掉，再按当前物料 SKU 自动匹配
  clearSelectionState()
  pruneSkuMap()
  autoMatch()
}

/** 固定配料时点"各码配不同规格"切到随尺码，并把原来固定的 SKU 带到每个码（RFC 028 #12、#14） */
function splitSkuBySize() {
  const fixed = skuMap.FIXED ? { ...skuMap.FIXED } : null
  form.skuMode = 'BY_SIZE'
  onSkuModeChange()
  if (fixed) {
    for (const slot of slots.value) {
      skuMap[slot.key] = { materialSkuId: fixed.materialSkuId, refPrice: fixed.refPrice ?? null }
    }
  }
}

/** 随款色时点"各码配不同规格"切到随款色和尺码，把每个颜色已配的 SKU 带到该色每个码，没配的颜色留空（RFC 028 #14） */
function splitColorSkuBySize() {
  const byColor = new Map<string, { materialSkuId: string; refPrice?: number | null }>()
  for (const color of props.colors) {
    const entry = skuMap[keyOf(color.id, null)]
    if (entry) byColor.set(color.id, { ...entry })
  }
  form.skuMode = 'BY_COLOR_SIZE'
  clearSelectionState()
  pruneSkuMap()
  for (const color of props.colors) {
    const entry = byColor.get(color.id)
    if (!entry) continue
    for (const sz of props.sizes) {
      skuMap[keyOf(color.id, sz)] = { materialSkuId: entry.materialSkuId, refPrice: entry.refPrice ?? null }
    }
  }
}

function splitBySize() {
  if (form.skuMode === 'BY_COLOR') splitColorSkuBySize()
  else if (form.skuMode === 'FIXED') splitSkuBySize()
}

/** 从物料库换一种物料：配料清空，按选的 SKU 先配上，再整套取默认值 */
async function onPickMaterial(rows: PickedRows) {
  const picked = (rows as MaterialGroupPickRow[])[0]
  if (!picked) return
  Object.keys(skuMap).forEach((k) => delete skuMap[k])
  clearSelectionState()
  Object.assign(form, {
    materialId: picked.materialId,
    materialCode: picked.code,
    materialName: picked.name,
    materialType: picked.materialType,
    unit: picked.unit,
    supplierId: null,
    supplierName: null,
  })
  await loadMaterialSkus(picked.materialId)
  // 新加的行按物料定配料方式（RFC 023 §15）：有几个颜色的随款色，否则固定；改已有的行不动用户选的方式
  const colored = new Set(picked.skus.map((k) => k.colorId).filter(Boolean)).size > 1
  if (!props.editingRow && colored && form.skuMode === 'FIXED') form.skuMode = 'BY_COLOR'
  if (form.skuMode === 'FIXED') {
    if (picked.skus.length === 1) skuMap.FIXED = { materialSkuId: picked.skus[0]!.id, refPrice: null }
  } else {
    autoMatch()
  }
  await applyDefaults(true)
}

async function onSkuChange(key: string, skuId: string | null) {
  if (skuId == null) delete skuMap[key]
  else skuMap[key] = { materialSkuId: skuId, refPrice: null }
  await applyDefaults(false)
}

async function applyBatchSku(skuId: string | null) {
  if (!skuId) return
  const checkedSet = new Set(checkedSizes.value)
  const targetSizes = props.sizes.filter((sz) => checkedSet.has(sz))
  if (!targetSizes.length) return
  if (form.skuMode === 'BY_COLOR_SIZE') {
    for (const sz of targetSizes) {
      for (const color of props.colors) {
        skuMap[keyOf(color.id, sz)] = { materialSkuId: skuId, refPrice: null }
      }
    }
  } else {
    for (const sz of targetSizes) {
      skuMap[keyOf(null, sz)] = { materialSkuId: skuId, refPrice: null }
    }
  }
  clearSelectionState()
  await applyDefaults(false)
}

async function applyBatchSpec(spec: string | null) {
  if (!spec) return
  const checkedSet = new Set(checkedSizes.value)
  const targetSizes = props.sizes.filter((sz) => checkedSet.has(sz))
  if (!targetSizes.length) return
  const currentSkuIds: Record<string, string | undefined> = {}
  for (const [k, v] of Object.entries(skuMap)) currentSkuIds[k] = v.materialSkuId
  const plan = planSpecSwap({
    sizes: targetSizes,
    colors: props.colors,
    skus: materialSkus.value,
    currentSkuIds,
    targetSpec: spec,
  })
  const updatedEntries = Object.entries(plan.updates)
  for (const [key, skuId] of updatedEntries) {
    skuMap[key] = { materialSkuId: skuId, refPrice: null }
  }
  const summary = formatSpecSwapSummary(plan, spec)
  if (summary.ok) ElMessage.success(summary.text)
  else ElMessage({ type: 'warning', message: summary.text, duration: 8000, showClose: true })
  clearSelectionState()
  if (updatedEntries.length) await applyDefaults(false)
}

async function onSupplierChange(id: string | null | undefined) {
  form.supplierId = id ?? null
  if (!form.supplierId) form.supplierName = null
  await applyDefaults(false)
}

/** 单价按库存单位，旁边提示换回采购单位的价（01 §4.4） */
const purchaseHint = computed(() => {
  const def = lastDefault.value
  if (!def || form.refPrice == null || def.purchaseUnit === def.unit) return ''
  return `合 ${formatPrice(form.refPrice * def.conversionFactor)} 元/${units.labelOf(def.purchaseUnit)}`
})

/** 一键填写（RFC 012 §5.5）：大多数物料各码用量一样，填好基码一下铺到所有码，再改不一样的 */
function sameForAllSizes() {
  const base = form.sizeUsages[props.baseSize]
  if (base == null) {
    ElMessage.warning(`先填基码 ${props.baseSize} 的用量`)
    return
  }
  for (const sz of props.sizes) form.sizeUsages[sz] = base
}

function submit() {
  if (!form.materialId) {
    ElMessage.warning('先选物料')
    return
  }
  if (!form.part) {
    ElMessage.warning('选一个部位')
    return
  }
  const skus: BomSkuForm[] = []
  const skuInfo: BomDraftRow['skuInfo'] = {}
  for (const slot of slots.value) {
    const hit = skuMap[slot.key]
    if (!hit) continue
    skus.push({ colorId: slot.colorId, sizeCode: slot.sizeCode, materialSkuId: hit.materialSkuId, refPrice: hit.refPrice })
    const sku = skuOf(hit.materialSkuId)
    if (sku) skuInfo[sku.id] = { code: sku.code, colorId: sku.colorId, colorName: sku.colorName, colorHex: sku.colorHex, spec: sku.spec, status: sku.status }
  }
  if (!skus.length) {
    ElMessage.warning('至少配一个 SKU')
    return
  }

  emit('save', {
    part: form.part,
    materialId: form.materialId,
    materialCode: form.materialCode,
    materialName: form.materialName,
    materialType: form.materialType,
    unit: form.unit,
    skuMode: form.skuMode,
    usageMode: form.usageMode,
    usageQty: form.usageMode === 'UNIFORM' ? form.usageQty : null,
    sizeUsages: form.usageMode === 'BY_SIZE' ? { ...form.sizeUsages } : {},
    lossPct: form.lossPct,
    source: form.source,
    supplierId: form.supplierId,
    supplierName: form.supplierName,
    refPrice: form.refPrice,
    priceSourceId: form.priceSourceId,
    priceTaxIncluded: form.priceTaxIncluded,
    priceFreightIncluded: form.priceFreightIncluded,
    remark: orNull(form.remark),
    skus,
    skuInfo,
  })
  guard.markSaved()
  visible.value = false
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="editingRow ? `改物料行 · ${editingRow.materialName}` : '加一行物料'"
    :width="colorSizeMode ? 'min(880px, 94vw)' : 'min(720px, 94vw)'"
    :close-on-click-modal="false"
    :before-close="guard.beforeClose"
  >
    <el-form label-position="top" class="form-grid">
      <el-form-item label="部位">
        <BomPartSelect v-model="form.part" />
      </el-form-item>
      <el-form-item label="物料">
        <div class="mat-box">
          <span v-if="form.materialId"><span class="code">{{ form.materialCode }}</span> {{ form.materialName }}</span>
          <span v-else class="dim">还没选</span>
          <el-button size="small" @click="picking = true">{{ form.materialId ? '换物料' : '从物料库选' }}</el-button>
        </div>
      </el-form-item>

      <el-form-item label="配料方式">
        <el-select v-model="form.skuMode" filterable @change="onSkuModeChange">
          <el-option v-for="(lbl, k) in BOM_SKU_MODE" :key="k" :label="lbl" :value="k">
            <span class="sku-mode-opt">
              <span>{{ lbl }}</span>
              <span class="dim small">{{ BOM_SKU_MODE_HINT[k] }}</span>
            </span>
          </el-option>
        </el-select>
      </el-form-item>
      <el-form-item label="用量方式">
        <el-segmented v-model="form.usageMode" :options="Object.entries(BOM_USAGE_MODE).map(([value, label]) => ({ label, value }))" />
      </el-form-item>

      <template v-if="mergedSizeMode">
        <el-form-item label="配料与各码用量" class="full">
          <div class="size-sku-box">
            <div v-if="form.materialId && sizeSlots.length" class="slot-batch">
              <el-checkbox
                :model-value="allSizesChecked"
                :indeterminate="someSizesChecked"
                @update:model-value="toggleAllSizes"
              >
                全选
              </el-checkbox>
              <template v-if="checkedSizes.length">
                <span class="dim small">已勾 {{ checkedSizes.length }} 个码</span>
                <span class="small">配成</span>
                <el-select
                  :model-value="batchSkuId"
                  size="small"
                  filterable
                  placeholder="选 SKU"
                  class="batch-sel"
                  @update:model-value="(v: string | null) => applyBatchSku(v)"
                >
                  <el-option v-for="s in enabledSkuOptions" :key="s.id" :label="skuLabel(s)" :value="s.id" />
                </el-select>
              </template>
            </div>
            <div class="size-sku-scroll">
              <table class="size-sku-table" :class="{ 'with-price': showSizeSkuPrice }">
                <thead>
                  <tr>
                    <th v-if="form.materialId" class="col-check" aria-label="勾选" />
                    <th class="col-size">尺码</th>
                    <th class="col-sku">规格</th>
                    <th class="col-usage">用量<span v-if="form.unit" class="dim">（{{ units.labelOf(form.unit) }}）</span></th>
                    <th v-if="showSizeSkuPrice" class="col-price">单价</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="row in sizeSlots" :key="row.key" :class="{ base: row.sizeCode === baseSize }">
                    <td v-if="form.materialId" class="col-check">
                      <span
                        class="check-wrap"
                        @mousedown.capture="captureShift"
                        @keydown.capture="captureShift"
                        @click.capture="captureShift"
                      >
                        <el-checkbox
                          :model-value="checkedSizes.includes(row.sizeCode)"
                          :aria-label="`勾选 ${row.sizeCode}`"
                          @update:model-value="(v) => toggleSize(row.sizeCode, v)"
                        />
                      </span>
                    </td>
                    <td class="col-size">
                      <span class="sz">{{ row.sizeCode }}<small v-if="row.sizeCode === baseSize">基码</small></span>
                    </td>
                    <td class="col-sku">
                      <span v-if="!form.materialId" class="dim small">先选物料</span>
                      <template v-else>
                        <el-select
                          :model-value="skuMap[row.key]?.materialSkuId"
                          size="small"
                          filterable
                          clearable
                          placeholder="选 SKU"
                          class="slot-sel"
                          :class="{ stopped: skuOf(skuMap[row.key]?.materialSkuId)?.status === 0 }"
                          @update:model-value="(v: string | null) => onSkuChange(row.key, v ?? null)"
                        >
                          <el-option v-for="s in skuOptions" :key="s.id" :label="skuLabel(s)" :value="s.id" :disabled="s.status !== 1">
                            <span :class="{ danger: s.status !== 1 }">{{ skuLabel(s) }}<template v-if="s.status !== 1">（已停用）</template></span>
                          </el-option>
                        </el-select>
                        <div v-if="skuOf(skuMap[row.key]?.materialSkuId)?.status === 0" class="danger small stopped-hint">已停用，生效时会被拦</div>
                      </template>
                    </td>
                    <td class="col-usage">
                      <el-input-number v-model="form.sizeUsages[row.sizeCode]" size="small" :min="0" :precision="4" :controls="false" />
                    </td>
                    <td v-if="showSizeSkuPrice" class="col-price num dim small">
                      {{ skuMap[row.key]?.refPrice != null ? formatPrice(skuMap[row.key]?.refPrice) : '—' }}
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
          <div class="size-actions">
            <el-button link type="primary" @click="sameForAllSizes">各码都填成基码的用量</el-button>
          </div>
        </el-form-item>
      </template>

      <template v-else-if="colorSizeMode">
        <el-form-item :label="form.usageMode === 'BY_SIZE' ? '配料与各码用量' : '配料'" class="full">
          <div v-if="!sizes.length" class="dim">款式还没有尺码</div>
          <div v-else-if="form.usageMode === 'UNIFORM' && !form.materialId" class="dim">先选物料</div>
          <div v-else-if="form.usageMode === 'UNIFORM' && !colors.length" class="dim">款式还没有颜色</div>
          <template v-else>
            <div class="size-sku-box">
              <div v-if="showColorSizeCheck" class="slot-batch">
                <el-checkbox
                  :model-value="allSizesChecked"
                  :indeterminate="someSizesChecked"
                  @update:model-value="toggleAllSizes"
                >
                  全选
                </el-checkbox>
                <template v-if="checkedSizes.length">
                  <span class="dim small">已勾 {{ checkedSizes.length }} 个码</span>
                  <template v-if="canBatchSwapSpec">
                    <span class="small">规格换成</span>
                    <el-select
                      :model-value="batchSpec"
                      size="small"
                      filterable
                      placeholder="选规格"
                      class="batch-sel"
                      @update:model-value="(v: string | null) => applyBatchSpec(v)"
                    >
                      <el-option v-for="sp in specOptions" :key="sp" :label="sp" :value="sp" />
                    </el-select>
                  </template>
                  <template v-else>
                    <span class="small">配成</span>
                    <el-select
                      :model-value="batchSkuId"
                      size="small"
                      filterable
                      placeholder="选 SKU"
                      class="batch-sel"
                      @update:model-value="(v: string | null) => applyBatchSku(v)"
                    >
                      <el-option v-for="s in enabledSkuOptions" :key="s.id" :label="skuLabel(s)" :value="s.id" />
                    </el-select>
                  </template>
                </template>
              </div>
              <div class="size-sku-scroll">
                <table class="size-sku-table color-size-table" :class="{ 'has-check': showColorSizeCheck }">
                  <thead>
                    <tr>
                      <th v-if="showColorSizeCheck" class="col-check" aria-label="勾选" />
                      <th class="col-size">尺码</th>
                      <th v-for="color in colors" :key="color.id" class="col-color-sku">{{ color.name }}</th>
                      <th v-if="form.usageMode === 'BY_SIZE'" class="col-usage">
                        用量<span v-if="form.unit" class="dim">（{{ units.labelOf(form.unit) }}）</span>
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="sz in sizes" :key="sz" :class="{ base: sz === baseSize }">
                      <td v-if="showColorSizeCheck" class="col-check">
                        <span
                          class="check-wrap"
                          @mousedown.capture="captureShift"
                          @keydown.capture="captureShift"
                          @click.capture="captureShift"
                        >
                          <el-checkbox
                            :model-value="checkedSizes.includes(sz)"
                            :aria-label="`勾选 ${sz}`"
                            @update:model-value="(v) => toggleSize(sz, v)"
                          />
                        </span>
                      </td>
                      <td class="col-size">
                        <span class="sz">{{ sz }}<small v-if="sz === baseSize">基码</small></span>
                      </td>
                      <td v-for="color in colors" :key="color.id" class="col-color-sku">
                        <span v-if="!form.materialId" class="dim small">先选物料</span>
                        <template v-else>
                          <el-select
                            :model-value="skuMap[keyOf(color.id, sz)]?.materialSkuId"
                            size="small"
                            filterable
                            clearable
                            placeholder="选 SKU"
                            class="slot-sel"
                            :class="{ stopped: skuOf(skuMap[keyOf(color.id, sz)]?.materialSkuId)?.status === 0 }"
                            @update:model-value="(v: string | null) => onSkuChange(keyOf(color.id, sz), v ?? null)"
                          >
                            <el-option v-for="s in skuOptions" :key="s.id" :label="skuLabel(s)" :value="s.id" :disabled="s.status !== 1">
                              <span :class="{ danger: s.status !== 1 }">{{ skuLabel(s) }}<template v-if="s.status !== 1">（已停用）</template></span>
                            </el-option>
                          </el-select>
                          <div v-if="skuOf(skuMap[keyOf(color.id, sz)]?.materialSkuId)?.status === 0" class="danger small stopped-hint">已停用，生效时会被拦</div>
                          <div v-if="canSeeCost && skuMap[keyOf(color.id, sz)]?.refPrice != null" class="dim num small cell-price">单价 {{ formatPrice(skuMap[keyOf(color.id, sz)]?.refPrice) }}</div>
                        </template>
                      </td>
                      <td v-if="form.usageMode === 'BY_SIZE'" class="col-usage">
                        <el-input-number v-model="form.sizeUsages[sz]" size="small" :min="0" :precision="4" :controls="false" />
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </div>
            <div v-if="form.usageMode === 'BY_SIZE'" class="size-actions">
              <el-button link type="primary" @click="sameForAllSizes">各码都填成基码的用量</el-button>
            </div>
          </template>
        </el-form-item>

        <el-form-item v-if="form.usageMode === 'UNIFORM'" :label="`用量（${units.labelOf(form.unit) || '库存单位'} / 件）`">
          <el-input-number v-model="form.usageQty" :min="0" :precision="4" :controls="false" />
        </el-form-item>
      </template>

      <template v-else>
        <el-form-item label="配料" class="full">
          <div v-if="!form.materialId" class="dim">先选物料</div>
          <div v-else class="slot-list">
            <div v-if="form.skuMode === 'BY_SIZE' && sizes.length" class="slot-batch">
              <el-checkbox
                :model-value="allSizesChecked"
                :indeterminate="someSizesChecked"
                @update:model-value="toggleAllSizes"
              >
                全选
              </el-checkbox>
              <template v-if="checkedSizes.length">
                <span class="dim small">已勾 {{ checkedSizes.length }} 个码</span>
                <span class="small">配成</span>
                <el-select
                  :model-value="batchSkuId"
                  size="small"
                  filterable
                  placeholder="选 SKU"
                  class="batch-sel"
                  @update:model-value="(v: string | null) => applyBatchSku(v)"
                >
                  <el-option v-for="s in enabledSkuOptions" :key="s.id" :label="skuLabel(s)" :value="s.id" />
                </el-select>
              </template>
            </div>
            <div v-for="slot in slots" :key="slot.key" class="slot-row">
              <span
                v-if="form.skuMode === 'BY_SIZE' && slot.sizeCode"
                class="check-wrap"
                @mousedown.capture="captureShift"
                @keydown.capture="captureShift"
                @click.capture="captureShift"
              >
                <el-checkbox
                  :model-value="checkedSizes.includes(slot.sizeCode)"
                  :aria-label="`勾选 ${slot.sizeCode}`"
                  @update:model-value="(v) => toggleSize(slot.sizeCode!, v)"
                />
              </span>
              <span class="slot-lbl">{{ slot.label }}</span>
              <el-select
                :model-value="skuMap[slot.key]?.materialSkuId"
                size="small"
                filterable
                clearable
                placeholder="选 SKU"
                class="slot-sel"
                :class="{ stopped: skuOf(skuMap[slot.key]?.materialSkuId)?.status === 0 }"
                @update:model-value="(v: string | null) => onSkuChange(slot.key, v ?? null)"
              >
                <el-option v-for="s in skuOptions" :key="s.id" :label="skuLabel(s)" :value="s.id" :disabled="s.status !== 1">
                  <span :class="{ danger: s.status !== 1 }">{{ skuLabel(s) }}<template v-if="s.status !== 1">（已停用）</template></span>
                </el-option>
              </el-select>
              <span v-if="skuOf(skuMap[slot.key]?.materialSkuId)?.status === 0" class="danger small">已停用，生效时会被拦</span>
              <span v-if="canSeeCost && skuMap[slot.key]?.refPrice != null" class="dim num small">单价 {{ formatPrice(skuMap[slot.key]?.refPrice) }}</span>
            </div>
          </div>
          <div v-if="canSplitBySize" class="size-actions">
            <el-button link type="primary" @click="splitBySize">各码配不同规格</el-button>
          </div>
        </el-form-item>

        <el-form-item v-if="form.usageMode === 'UNIFORM'" :label="`用量（${units.labelOf(form.unit) || '库存单位'} / 件）`">
          <el-input-number v-model="form.usageQty" :min="0" :precision="4" :controls="false" />
        </el-form-item>
        <el-form-item v-else label="各码用量" class="full">
          <div class="size-grid">
            <div v-for="sz in sizes" :key="sz" class="size-cell" :class="{ base: sz === baseSize }">
              <span class="sz">{{ sz }}<small v-if="sz === baseSize">基码</small></span>
              <el-input-number v-model="form.sizeUsages[sz]" size="small" :min="0" :precision="4" :controls="false" />
            </div>
          </div>
          <div class="size-actions">
            <el-button link type="primary" @click="sameForAllSizes">各码都填成基码的用量</el-button>
          </div>
        </el-form-item>
      </template>
      <el-form-item label="损耗 %">
        <el-input-number v-model="form.lossPct" :min="0" :max="100" :precision="2" :controls="false" />
      </el-form-item>

      <el-form-item label="物料来源">
        <el-select v-model="form.source" filterable>
          <el-option v-for="s in SOURCE_OPTIONS" :key="s" :label="MATERIAL_SOURCE_LABEL[s]" :value="s" />
        </el-select>
      </el-form-item>
      <el-form-item label="供应商">
        <SupplierSelect :model-value="form.supplierId" :label="form.supplierName" clearable @update:model-value="onSupplierChange" />
      </el-form-item>

      <el-form-item v-if="canSeeCost" :label="`参考单价（元 / ${units.labelOf(form.unit) || '库存单位'}）`">
        <el-input-number v-model="form.refPrice" :min="0" :precision="4" :controls="false" />
        <span v-if="purchaseHint" class="dim small">{{ purchaseHint }}</span>
      </el-form-item>
      <el-form-item v-if="canSeeCost" label="单价口径">
        <div class="checks">
          <el-checkbox v-model="form.priceTaxIncluded">含税</el-checkbox>
          <el-checkbox v-model="form.priceFreightIncluded">含运费</el-checkbox>
        </div>
      </el-form-item>

      <el-form-item label="备注" class="full">
        <el-input v-model="form.remark" maxlength="120" placeholder="选填" />
      </el-form-item>
    </el-form>

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" @click="submit">确定</el-button>
    </template>
  </el-dialog>

  <DataPick v-model="picking" kind="material" single :params="pickParams" @pick="onPickMaterial" />
</template>

<style scoped>
.form-grid :deep(.el-select),
.form-grid :deep(.el-input-number) {
  width: 100%;
}

.form-grid .full {
  min-width: 0;
}

.form-grid .full :deep(.el-form-item__content) {
  min-width: 0;
}

.mat-box {
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 32px;
  font-size: 13px;
}

.size-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(96px, 1fr));
  gap: 8px;
  width: 100%;
}

.size-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 6px 8px;
  background: var(--lm-subtle);
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius-sm);
}

.size-cell.base {
  background: var(--lm-accent-bg);
  border-color: var(--lm-accent-line);
}

.size-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 16px;
  width: 100%;
  margin-top: 6px;
}

.size-actions .el-button + .el-button {
  margin-left: 0;
}

.size-sku-box {
  width: 100%;
  max-width: 100%;
  min-width: 0;
  overflow: hidden;
  background: var(--lm-paper);
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius);
}

.size-sku-scroll {
  width: 100%;
  max-height: 280px;
  overflow: auto;
}

.size-sku-table {
  width: 100%;
  min-width: 480px;
  border-collapse: collapse;
  font-size: 12.5px;
}

.size-sku-table.with-price {
  min-width: 560px;
}

.size-sku-table th,
.size-sku-table td {
  padding: 6px 8px;
  text-align: left;
  vertical-align: middle;
  border-bottom: 1px solid var(--lm-line-soft);
}

.size-sku-table th {
  position: sticky;
  top: 0;
  z-index: 1;
  font-size: 12px;
  font-weight: 500;
  color: var(--lm-muted);
  white-space: nowrap;
  background: var(--lm-subtle);
}

.size-sku-table tbody tr:last-child td {
  border-bottom: none;
}

.size-sku-table tbody tr.base td {
  background: var(--lm-accent-bg);
}

.size-sku-table .col-check {
  width: 36px;
  padding-right: 4px;
  text-align: center;
}

.size-sku-table .col-check :deep(.el-checkbox) {
  height: auto;
}

.size-sku-table .col-size {
  width: 1%;
  white-space: nowrap;
}

.size-sku-table .col-sku {
  min-width: 220px;
}

/* 用量是数字列：表头、输入框里的数都靠右，和单价一列一个对法 */
.size-sku-table .col-usage {
  width: 124px;
  text-align: right;
}

.size-sku-table .col-usage :deep(.el-input-number) {
  width: 100%;
}

.size-sku-table .col-usage :deep(.el-input__inner) {
  text-align: right;
}

.size-sku-table .col-price {
  width: 84px;
  text-align: right;
  white-space: nowrap;
}

.size-sku-table .stopped-hint,
.size-sku-table .cell-price {
  margin-top: 2px;
  line-height: 1.3;
}

.color-size-table {
  --check-col-w: 0px;

  min-width: 100%;
  border-collapse: separate;
  border-spacing: 0;
}

.color-size-table.has-check {
  --check-col-w: 36px;
}

.color-size-table th {
  z-index: 2;
}

.color-size-table .col-check {
  position: sticky;
  left: 0;
  z-index: 1;
  width: 36px;
  min-width: 36px;
  max-width: 36px;
  padding: 6px 4px;
  background: var(--lm-paper);
}

.color-size-table .col-size {
  position: sticky;
  left: var(--check-col-w);
  z-index: 1;
  padding-right: 12px;
  background: var(--lm-paper);
  border-right: 1px solid var(--lm-line-soft);
}

.color-size-table thead .col-check,
.color-size-table thead .col-size {
  z-index: 3;
  background: var(--lm-subtle);
}

.color-size-table tbody tr.base .col-check,
.color-size-table tbody tr.base .col-size {
  background: var(--lm-accent-bg);
}

.color-size-table .col-color-sku {
  min-width: 196px;
}

.color-size-table .col-usage {
  min-width: 116px;
}

.check-wrap {
  display: inline-flex;
  align-items: center;
  user-select: none;
}

.sku-mode-opt {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.sku-mode-opt .dim {
  font-weight: 400;
}

.sz {
  font-size: 12px;
  font-weight: 600;
}

.sz small {
  margin-left: 3px;
  color: var(--lm-accent-2);
}

.slot-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  width: 100%;
  max-width: 100%;
  min-width: 0;
  max-height: 240px;
  padding: 8px;
  overflow: auto;
  background: var(--lm-subtle);
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius);
}

.slot-batch {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding-bottom: 6px;
  margin-bottom: 2px;
  border-bottom: 1px solid var(--lm-line-soft);
}

.slot-batch .batch-sel {
  width: min(240px, 100%);
}

.size-sku-box .slot-batch {
  padding: 6px 10px;
  margin-bottom: 0;
  background: var(--lm-subtle);
}

.slot-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
}

.slot-lbl {
  flex: none;
  width: 110px;
  color: var(--lm-ink-2);
}

.slot-row .slot-sel {
  width: 260px;
}

.slot-sel.stopped :deep(.el-select__wrapper) {
  box-shadow: 0 0 0 1px var(--lm-danger-text) inset;
}

.danger {
  color: var(--lm-danger-text);
}

.small {
  font-size: 12px;
}

.checks {
  display: flex;
  align-items: center;
  gap: 14px;
  min-height: 32px;
}
</style>
