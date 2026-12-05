<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { styleApi, type SkuPricePatch } from '@/api/style'
import { SKU_PRICES, type SkuPrices, type StyleColor, type StyleDetail, type StyleSku } from '@/types/style'
import type { FileVO } from '@/types/system'
import ImageUpload from '@/components/ImageUpload.vue'
import BatchBar from '@/components/BatchBar.vue'
import type { BatchAction } from '@/components/batchBar'
import StatusTag from '@/components/StatusTag.vue'
import { useFieldAccess } from '@/composables/useFieldAccess'
import { formatPrice } from '@/utils/format'
import { confirmRemove } from '@/views/basic/common'
import ColorImages, { type ColorDraft } from './ColorImages.vue'
import SkuPriceFields from './SkuPriceFields.vue'

/**
 * 款式详情的"颜色尺码"页签（RFC 005 §9，RFC 023 §12–§14）。
 * - 颜色：每个颜色一张图（同一颜色的 SKU 共用，主图取第一个有图的颜色），能换不能删；加颜色时一起传图。
 * - 上面两排块：颜色、尺码。点亮几个 = 筛 SKU 表，"生成 SKU"只补点亮的颜色 × 尺码里还没有的；都不点 = 全部。
 * - SKU 表：7 种价格（成本价看权限）；条码在格子里改，价格点"改"。按块、SKU 码筛好以后"批量设价"改筛出来的全部
 *   （用户 12-04 定：甲方说的"一键同步价格"就是这个）。
 * - 勾了几行，底下出批量条（RFC 024 §10）：设价、启用、停用、删除，只改勾的；只做能做的（停用的才启用……），
 *   没成功的列原因、留着勾。要整个尺码、整个颜色一起停用：点亮它，表头勾全部，点"停用"。
 *
 *   <StyleSkusTab :style-id="id" :detail="s" :skus="skus" :can-edit :can-remove @changed="refresh" />
 */
const props = defineProps<{ styleId: string; detail: StyleDetail; skus: StyleSku[]; canEdit: boolean; canRemove: boolean }>()
const emit = defineEmits<{ changed: [] }>()
const { canSeeCost } = useFieldAccess()
const priceCols = computed(() => SKU_PRICES.filter((f) => !f.cost || canSeeCost.value))
const d = computed(() => props.detail)
const working = ref(false)
const changed = () => emit('changed')

// ---------- 颜色：图、顺序、启用停用、去掉 ----------
async function saveColorImage(c: StyleColor, files: FileVO[]) {
  const file = files[0]
  if (!file) {
    ElMessage.warning('颜色的图只能换、不能删：点图上的"换"传一张新的')
    changed()
    return
  }
  await styleApi.setColorImage(props.styleId, c.colorId, file)
  ElMessage.success(`${c.name} 的图换好了`)
  changed()
}

async function move(index: number, step: -1 | 1) {
  const ids = d.value.colors.map((c) => c.colorId)
  const target = index + step
  if (target < 0 || target >= ids.length) return
  ;[ids[index], ids[target]] = [ids[target]!, ids[index]!]
  await styleApi.reorderColors(props.styleId, ids)
  changed()
}

async function toggleColor(c: StyleColor) {
  if (c.status === 1) {
    try {
      await ElMessageBox.confirm(`停用后订单里选不到 ${c.name} 的 SKU，已有的不受影响；生成 SKU 时跳过它。`, `停用颜色 ${c.code} ${c.name}`, {
        confirmButtonText: '停用',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      })
    } catch {
      return
    }
    await styleApi.disableColor(props.styleId, c.colorId)
  } else {
    await styleApi.enableColor(props.styleId, c.colorId)
  }
  changed()
}

async function removeColor(c: StyleColor) {
  await confirmRemove(`去掉颜色 ${c.code} ${c.name}`, '这个颜色还没生成 SKU，去掉以后可以再加回来。')
  await styleApi.removeColor(props.styleId, c.colorId)
  ElMessage.success(`去掉了 ${c.name}`)
  changed()
}

// ---------- 加颜色：每个颜色一张图 ----------
const adding = ref<ColorDraft[]>([])
const addingSkus = computed(() => adding.value.length * d.value.sizes.length)

async function addColors() {
  const missing = adding.value.filter((c) => !c.image).length
  if (missing) {
    ElMessage.warning(`还有 ${missing} 个颜色没传图`)
    return
  }
  working.value = true
  try {
    await styleApi.addColors(props.styleId, adding.value.map((c) => ({ colorId: c.colorId, image: c.image! })))
    const created = await styleApi.generateSkus(props.styleId, { colorIds: adding.value.map((c) => c.colorId) })
    ElMessage.success(`加了 ${adding.value.length} 个颜色，生成 ${created} 个 SKU`)
    adding.value = []
  } finally {
    working.value = false
    changed()
  }
}

// ---------- 两排块：筛 SKU、挑要生成的 ----------
const enabledColors = computed(() => d.value.colors.filter((c) => c.status === 1 && c.colorStatus === 1))
const litColors = ref<string[]>([])
const litSizes = ref<string[]>([])
const skuKeyword = ref('')

function toggle(which: 'color' | 'size', value: string) {
  const list = which === 'color' ? litColors : litSizes
  list.value = list.value.includes(value) ? list.value.filter((v) => v !== value) : [...list.value, value]
}

function clearFilters() {
  litColors.value = []
  litSizes.value = []
  skuKeyword.value = ''
}

const filtered = computed(() => {
  const colors = new Set(litColors.value)
  const sizes = new Set(litSizes.value)
  const words = skuKeyword.value.trim().toUpperCase().split(/[\s,，、]+/).filter(Boolean)
  return props.skus.filter((k) => (!colors.size || colors.has(k.colorId))
    && (!sizes.size || sizes.has(k.sizeCode))
    && (!words.length || words.some((w) => k.code.toUpperCase().includes(w) || (k.barcode ?? '').toUpperCase().includes(w))))
})
const filtering = computed(() => litColors.value.length > 0 || litSizes.value.length > 0 || !!skuKeyword.value.trim())

/** 点亮的颜色 × 尺码里还没有 SKU 的个数（没点 = 全部启用的颜色、全部尺码） */
const toGenerate = computed(() => {
  const colors = litColors.value.length ? enabledColors.value.filter((c) => litColors.value.includes(c.colorId)) : enabledColors.value
  const sizes = litSizes.value.length ? d.value.sizes.filter((s) => litSizes.value.includes(s)) : d.value.sizes
  const have = new Set(props.skus.map((k) => `${k.colorId}/${k.sizeCode}`))
  return colors.reduce((n, c) => n + sizes.filter((s) => !have.has(`${c.colorId}/${s}`)).length, 0)
})

async function generate() {
  working.value = true
  try {
    const created = await styleApi.generateSkus(props.styleId, { colorIds: litColors.value, sizeCodes: litSizes.value })
    if (created) ElMessage.success(`生成了 ${created} 个 SKU`)
    else ElMessage.info('点亮的颜色 × 尺码都有 SKU 了，没有要补的')
  } finally {
    working.value = false
    changed()
  }
}

// ---------- 勾选、批量设价、批量启用停用删除 ----------
const checked = ref<StyleSku[]>([])
const tableRef = ref()
/** 批量条上逐条调单条接口的（设价是一个批量接口，放插槽里） */
const batchActions = computed<BatchAction<StyleSku>[]>(() => [
  ...(props.canEdit ? [
    { label: '启用', can: (k: StyleSku) => k.status !== 1, run: (k: StyleSku, o) => styleApi.enableSku(props.styleId, k.id, o) },
    {
      label: '停用', can: (k: StyleSku) => k.status === 1, run: (k: StyleSku, o) => styleApi.disableSku(props.styleId, k.id, o),
      confirm: '停用后订单里选不到这些 SKU，已有的订单照常生产；随时可以启用。',
    },
  ] satisfies BatchAction<StyleSku>[] : []),
  ...(props.canRemove ? [{
    label: '删除', danger: true, run: (k: StyleSku, o) => styleApi.removeSku(props.styleId, k.id, o),
    confirm: '删除以后找不回来，可以再点「生成 SKU」补上。已经下过订单、录过价格的删不掉，会列出来，请改成停用。',
  }] satisfies BatchAction<StyleSku>[] : []),
])
const targets = computed(() => (checked.value.length ? checked.value : filtered.value))
const emptyPrices = (): SkuPrices => ({ tagPrice: null, listPrice: null, costPrice: null, agentPrice: null, barePrice: null, baseSalePrice: null, guidePrice: null })
const batch = reactive({ open: false, prices: emptyPrices(), clear: [] as (keyof SkuPrices)[] })

function openBatch() {
  Object.assign(batch, { open: true, prices: emptyPrices(), clear: [] })
}

async function saveBatch() {
  const patch: SkuPricePatch = {}
  for (const f of priceCols.value) {
    if (batch.clear.includes(f.key)) patch[f.key] = null
    else if (batch.prices[f.key] != null) patch[f.key] = batch.prices[f.key]
  }
  const keys = Object.keys(patch)
  if (!keys.length) {
    ElMessage.warning('填一种以上的价格，或者勾"清空"')
    return
  }
  const list = targets.value
  try {
    await ElMessageBox.confirm(
      `${list.length} 个 SKU 的${keys.map((k) => SKU_PRICES.find((f) => f.key === k)!.label).join('、')}都改成填的数（勾了"清空"的清掉），没填的价格不动。`,
      `改 ${list.length} 个 SKU 的价格`,
      { confirmButtonText: '改', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  working.value = true
  try {
    const n = await styleApi.setSkuPrices(props.styleId, list.map((k) => k.id), patch)
    ElMessage.success(`改了 ${n} 个 SKU 的价格`)
    batch.open = false
    tableRef.value?.clearSelection()
  } finally {
    working.value = false
    changed()
  }
}

// ---------- 一个 SKU：条码在格子里改，价格点"改" ----------
const barcodes = reactive<Record<string, string>>({})
const barcodeOf = (k: StyleSku) => barcodes[k.id] ?? k.barcode ?? ''

function pricesOf(k: StyleSku): SkuPrices {
  return { tagPrice: k.tagPrice, listPrice: k.listPrice, costPrice: k.costPrice, agentPrice: k.agentPrice,
    barePrice: k.barePrice, baseSalePrice: k.baseSalePrice, guidePrice: k.guidePrice }
}

/** 改一个 SKU 是整体覆盖：看不到成本价的人不发 costPrice（发了 null 会被当成清空，后端也会忽略，两边都兜着） */
function priceBody(prices: SkuPrices): SkuPricePatch {
  if (canSeeCost.value) return prices
  const { costPrice: _hidden, ...rest } = prices
  return rest
}

async function saveBarcode(k: StyleSku) {
  const barcode = (barcodes[k.id] ?? '').trim() || null
  delete barcodes[k.id]
  if (barcode === k.barcode) return
  try {
    await styleApi.updateSku(props.styleId, k.id, { barcode, ...priceBody(pricesOf(k)) })
    ElMessage.success(`已保存 ${k.code}`)
  } finally {
    changed()
  }
}

const editing = reactive({ sku: null as StyleSku | null, prices: emptyPrices() })

function openEdit(k: StyleSku) {
  Object.assign(editing, { sku: k, prices: pricesOf(k) })
}

async function saveEdit() {
  const k = editing.sku!
  working.value = true
  try {
    await styleApi.updateSku(props.styleId, k.id, { barcode: k.barcode, ...priceBody(editing.prices) })
    ElMessage.success(`已保存 ${k.code} 的价格`)
    editing.sku = null
  } finally {
    working.value = false
    changed()
  }
}

async function toggleSku(k: StyleSku) {
  if (k.status === 1) {
    try {
      await ElMessageBox.confirm('停用后订单里选不到这个 SKU，已有的订单照常生产。', `停用 SKU ${k.code}`, {
        confirmButtonText: '停用',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      })
    } catch {
      return
    }
    await styleApi.disableSku(props.styleId, k.id)
  } else {
    await styleApi.enableSku(props.styleId, k.id)
  }
  changed()
}

async function removeSku(k: StyleSku) {
  await confirmRemove(`删除 SKU ${k.code}`, '删除以后找不回来，可以再点「生成 SKU」补上。已经下过订单、录过价格的删不掉，请改成停用。')
  await styleApi.removeSku(props.styleId, k.id)
  ElMessage.success(`已删除 ${k.code}`)
  changed()
}

const money = (v: number | null) => (v == null ? '—' : formatPrice(v))
const emptyText = computed(() => (props.skus.length ? '没有符合条件的 SKU：换几个颜色、尺码，或者清空筛选' : '还没有 SKU：先加颜色，再点「生成 SKU」'))
</script>

<template>
  <div class="skus-tab">
    <div v-if="d.missingColorImages" class="warnbar">
      {{ d.missingColorImages }} 个颜色还没有图：每个颜色要一张图（同一颜色的 SKU 都用它），草稿款式补齐了才能启用
    </div>

    <h4 class="sec">颜色<span class="dim">{{ d.colors.length }} 个 · 第一个有图的颜色是主图</span></h4>
    <ul v-if="d.colors.length" class="colors">
      <li v-for="(c, i) in d.colors" :key="c.colorId" :class="{ off: c.status !== 1 }">
        <div class="thumb">
          <ImageUpload :model-value="c.image ? [c.image] : []" single compact :disabled="!canEdit" :save="(files: FileVO[]) => saveColorImage(c, files)" />
        </div>
        <span class="swatch" :style="{ background: c.hex ?? undefined }" />
        <span class="code">{{ c.code }}</span>
        <span>{{ c.name }}</span>
        <StatusTag v-if="c.status !== 1" tone="off">停用</StatusTag>
        <span v-if="!c.image" class="danger-text">没有图</span>
        <span v-if="c.colorStatus !== 1" class="warn" title="基础资料里这个颜色停用了，生成 SKU 时跳过">基础里已停用</span>
        <span class="dim small">{{ c.skuCount }} 个 SKU</span>
        <span class="gap" />
        <template v-if="canEdit">
          <el-button link size="small" :disabled="i === 0" aria-label="上移" @click="move(i, -1)"><el-icon><Top /></el-icon></el-button>
          <el-button link size="small" :disabled="i === d.colors.length - 1" aria-label="下移" @click="move(i, 1)"><el-icon><Bottom /></el-icon></el-button>
          <el-button link size="small" @click="toggleColor(c)">{{ c.status === 1 ? '停用' : '启用' }}</el-button>
          <el-button v-if="c.skuCount === 0" link size="small" type="danger" @click="removeColor(c)">去掉</el-button>
        </template>
      </li>
    </ul>
    <p v-else class="dim">还没有颜色：在下面挑颜色、每个传一张图，加上就按 颜色 × 尺码 生成 SKU</p>

    <div v-if="canEdit" class="add">
      <ColorImages v-model="adding" :exclude="d.colors.map((c) => c.colorId)" />
      <div v-if="adding.length" class="add-acts">
        <el-button type="primary" :loading="working" @click="addColors">加 {{ adding.length }} 个颜色，生成 {{ addingSkus }} 个 SKU</el-button>
        <el-button @click="adding = []">不加了</el-button>
      </div>
    </div>

    <h4 class="sec">SKU<span class="dim">点亮颜色、尺码 = 筛下面的表，生成、批量设价都按筛出来的；勾上几行，底下出批量操作</span></h4>
    <div class="chips-row">
      <span class="chips-label">颜色</span>
      <button v-for="c in enabledColors" :key="c.colorId" type="button" class="chip" :class="{ on: litColors.includes(c.colorId) }" @click="toggle('color', c.colorId)">
        <span class="swatch" :style="{ background: c.hex ?? undefined }" />{{ c.name }}
      </button>
      <span v-if="!enabledColors.length" class="dim small">没有启用的颜色</span>
    </div>
    <div class="chips-row">
      <span class="chips-label">尺码</span>
      <button v-for="size in d.sizes" :key="size" type="button" class="chip" :class="{ on: litSizes.includes(size) }" @click="toggle('size', size)">{{ size }}</button>
    </div>
    <div class="toolbar">
      <el-input v-model="skuKeyword" class="kw" size="small" clearable prefix-icon="Search" placeholder="SKU 码、条码，几个用空格隔开" />
      <el-button v-if="filtering" size="small" link @click="clearFilters">清空筛选</el-button>
      <span class="dim small">{{ filtering ? `筛出 ${filtered.length} 个 / 共 ${skus.length} 个` : `共 ${skus.length} 个` }}</span>
      <span class="gap" />
      <el-button v-if="canEdit" size="small" :disabled="!toGenerate" :loading="working"
        :title="litColors.length || litSizes.length ? '点亮的颜色 × 尺码里还没有的' : '启用的颜色 × 尺码组里还没有的'" @click="generate">
        {{ toGenerate ? `生成 SKU（新增 ${toGenerate} 个）` : 'SKU 都有了' }}
      </el-button>
      <el-button v-if="canEdit && !checked.length" size="small" type="primary" :disabled="!targets.length" @click="openBatch">
        批量设价（{{ filtering ? `筛出的 ${filtered.length} 个` : `全部 ${skus.length} 个` }}）
      </el-button>
    </div>

    <el-table ref="tableRef" :data="filtered" row-key="id" scrollbar-always-on :row-class-name="({ row }) => (row.status === 1 ? '' : 'off')"
      :empty-text="emptyText" @selection-change="(rows: StyleSku[]) => (checked = rows)">
      <el-table-column v-if="canEdit || canRemove" type="selection" width="40" fixed="left" />
      <el-table-column label="SKU" width="180" class-name="code" prop="code" fixed="left" />
      <el-table-column label="颜色" min-width="100">
        <template #default="{ row }">
          <span class="color"><span class="swatch" :style="{ background: row.colorHex ?? undefined }" />{{ row.colorName }}</span>
        </template>
      </el-table-column>
      <el-table-column label="尺码" prop="sizeCode" width="80" />
      <el-table-column label="条码" width="170">
        <template #default="{ row }">
          <el-input v-if="canEdit" :model-value="barcodeOf(row as StyleSku)" size="small" class="code" maxlength="32" placeholder="手填或导入"
            @update:model-value="(v: string) => (barcodes[row.id] = v)" @change="saveBarcode(row as StyleSku)" />
          <span v-else class="code">{{ row.barcode ?? '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column v-for="f in priceCols" :key="f.key" :label="f.label" width="96" class-name="num" align="right">
        <template #default="{ row }">{{ money(row[f.key]) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="80" :fixed="canEdit || canRemove ? false : 'right'">
        <template #default="{ row }">
          <StatusTag :tone="row.status === 1 ? 'active' : 'off'">{{ row.status === 1 ? '启用' : '停用' }}</StatusTag>
        </template>
      </el-table-column>
      <el-table-column v-if="canEdit || canRemove" label="操作" width="190" align="right" fixed="right" :show-overflow-tooltip="false">
        <template #default="{ row }">
          <el-button v-if="canEdit" link @click="openEdit(row as StyleSku)">改价</el-button>
          <el-button v-if="canEdit" link @click="toggleSku(row as StyleSku)">{{ row.status === 1 ? '停用' : '启用' }}</el-button>
          <el-button v-if="canRemove" link type="danger" @click="removeSku(row as StyleSku)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <BatchBar :rows="checked" :table="tableRef" :actions="batchActions" unit="个" @done="changed">
      <template #before="{ running }">
        <el-button v-if="canEdit" size="small" :disabled="running" @click="openBatch">设价</el-button>
      </template>
    </BatchBar>

    <el-dialog v-model="batch.open" :title="`批量设价 · ${targets.length} 个 SKU`" width="min(640px, 96vw)" append-to-body>
      <p class="dim small">填了的价格改成这个数，空着的不动；要把某种价格清掉，勾下面的"清空"。</p>
      <SkuPriceFields v-model="batch.prices" blank-text="不改" />
      <div class="clear-row">
        <span class="dim small">清空：</span>
        <el-checkbox-group v-model="batch.clear" size="small">
          <el-checkbox v-for="f in priceCols" :key="f.key" :value="f.key">{{ f.label }}</el-checkbox>
        </el-checkbox-group>
      </div>
      <template #footer>
        <el-button @click="batch.open = false">取消</el-button>
        <el-button type="primary" :loading="working" @click="saveBatch">改 {{ targets.length }} 个 SKU</el-button>
      </template>
    </el-dialog>

    <el-dialog :model-value="!!editing.sku" :title="`改价 · ${editing.sku?.code ?? ''}`" width="min(640px, 96vw)" append-to-body
      @update:model-value="(v: boolean) => { if (!v) editing.sku = null }">
      <SkuPriceFields v-model="editing.prices" />
      <template #footer>
        <el-button @click="editing.sku = null">取消</el-button>
        <el-button type="primary" :loading="working" @click="saveEdit">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.warnbar {
  padding: 8px 12px;
  margin-bottom: 10px;
  font-size: 13px;
  color: var(--lm-pending-text);
  background: var(--lm-pending-bg);
  border: 1px solid var(--lm-pending-line);
  border-radius: var(--lm-radius);
}

.sec {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin: 18px 0 10px;
  font-size: 13px;
  font-weight: 600;
}

.sec:first-child {
  margin-top: 4px;
}

.sec .dim {
  font-size: 12px;
  font-weight: 400;
}

.colors {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-width: 820px;
  padding: 0;
  margin: 0;
  list-style: none;
}

.colors li {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 40px;
  padding: 4px 8px;
  font-size: 13px;
  border-radius: var(--lm-radius-sm);
}

.colors li:hover {
  background: var(--lm-hover);
}

.colors li.off {
  color: var(--lm-muted);
}

.thumb {
  flex: none;
}

.gap {
  flex: 1;
}

.small {
  font-size: 12px;
}

.warn {
  font-size: 12px;
  color: var(--lm-pending-text);
}

.danger-text {
  font-size: 12px;
  color: var(--lm-danger-text);
}

.add {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-width: 820px;
  padding: 12px;
  margin-top: 10px;
  background: var(--lm-sunken);
  border-radius: var(--lm-radius);
}

.add-acts,
.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.toolbar {
  margin: 10px 0;
}

.kw {
  width: 240px;
}

.chips-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
}

.chips-label {
  width: 32px;
  font-size: 12px;
  color: var(--lm-muted);
}

.chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 10px;
  font: inherit;
  font-size: 12px;
  color: var(--lm-ink);
  cursor: pointer;
  background: var(--lm-paper);
  border: 1px solid var(--lm-line);
  border-radius: 13px;
}

.chip.on {
  color: var(--lm-accent);
  background: var(--lm-accent-bg);
  border-color: var(--lm-accent-line);
}

.color {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}

.swatch {
  flex: none;
  width: 14px;
  height: 14px;
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius-sm);
}

.clear-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 12px;
}

:deep(.el-table__row.off) {
  color: var(--lm-muted);
}
</style>
