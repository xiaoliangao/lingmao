<script setup lang="ts">
import { computed, ref } from 'vue'
import type { ColorOption, MaterialGroupPickSku } from '@/types/basic'
import { BOM_SKU_MODE, type BomItem, type BomSku } from '@/types/techpack'

/**
 * 物料清单的"物料颜色"一格（RFC 023 §16）：在表格里直接配这一行用物料的哪个 SKU，不用每次点"改"。
 * - 固定：一个下拉，这个物料启用的 SKU（颜色、规格）。
 * - 随款色：写成"藏青→BK 黑、卡其→KQ 卡其"，没配上的标红；点开小弹层，每个款色一个下拉。
 * - 随尺码、随款色和尺码：格子多，照旧在"改这一行"里配，这里只写摘要。
 * 物料的 SKU 由父组件按物料缓存着（load），打开下拉才取；已配的 SKU 不在列表里（停用了）也照样显示。
 * 改了发出 change（新的 skus），父组件换进行里、再问一次单价。
 *
 *   <BomSkuCell :row="row" :colors="detail.colors" :editable="blk.editable" :load="materialSkusOf" @change="(skus) => onBomSkus(row, skus)" />
 */
const props = defineProps<{
  row: BomItem
  colors: ColorOption[]
  editable: boolean
  load: (materialId: string) => Promise<MaterialGroupPickSku[]>
}>()
const emit = defineEmits<{ change: [skus: BomSku[]] }>()

const loaded = ref<MaterialGroupPickSku[] | null>(null)
const loading = ref(false)
async function ensure() {
  if (loaded.value || loading.value) return
  loading.value = true
  try {
    loaded.value = await props.load(props.row.materialId)
  } catch {
    loaded.value = []
  } finally {
    loading.value = false
  }
}

const labelOf = (k: { code: string; colorName: string | null; spec: string | null }) => [k.colorName, k.spec].filter(Boolean).join(' · ') || k.code
const bomLabel = (s: BomSku) => labelOf({ code: s.skuCode, colorName: s.skuColorName, spec: s.skuSpec })

/** 下拉的选项：启用的 SKU；已配的（可能停用了、还没取到列表）也放进去，不然下拉里显示成一串 id */
const options = computed(() => {
  const list = (loaded.value ?? []).filter((k) => k.status === 1)
  const ids = new Set(list.map((k) => k.id))
  const extra = props.row.skus
    .filter((s) => !ids.has(s.materialSkuId))
    .filter((s, i, all) => all.findIndex((x) => x.materialSkuId === s.materialSkuId) === i)
    .map((s): MaterialGroupPickSku => ({ id: s.materialSkuId, code: s.skuCode, colorId: null, colorCode: null, colorName: s.skuColorName,
      colorHex: null, spec: s.skuSpec, status: s.skuStatus }))
  return [...list, ...extra]
})

function toBomSku(k: MaterialGroupPickSku, color: ColorOption | null): BomSku {
  const old = props.row.skus.find((s) => s.materialSkuId === k.id)
  return {
    colorId: color?.id ?? null,
    colorCode: color?.code ?? null,
    colorName: color?.name ?? null,
    colorHex: color?.hex ?? null,
    sizeCode: null,
    materialSkuId: k.id,
    skuCode: k.code,
    skuColorName: k.colorName,
    skuSpec: k.spec,
    skuStatus: k.status === 0 ? 0 : 1,
    refPrice: null,
    image: old?.image ?? null,
  }
}
const optionOf = (id: string) => options.value.find((k) => k.id === id)

// ---------- 固定 ----------
const fixedId = computed(() => props.row.skus[0]?.materialSkuId)
function setFixed(id: string | undefined) {
  const k = id ? optionOf(id) : undefined
  emit('change', k ? [toBomSku(k, null)] : [])
}

// ---------- 随款色 ----------
const byColor = computed(() =>
  props.colors.map((c) => ({ color: c, sku: props.row.skus.find((s) => s.colorId === c.id) ?? null })),
)
const missing = computed(() => byColor.value.filter((x) => !x.sku).length)
function setColor(color: ColorOption, id: string | undefined) {
  const rest = props.row.skus.filter((s) => s.colorId !== color.id)
  const k = id ? optionOf(id) : undefined
  const next = k ? [...rest, toBomSku(k, color)] : rest
  // 按款色的顺序排，和"改这一行"里一样
  const order = new Map(props.colors.map((c, i) => [c.id, i]))
  emit('change', next.sort((a, b) => (order.get(a.colorId ?? '') ?? 0) - (order.get(b.colorId ?? '') ?? 0)))
}
/** 同色的排在前面，好挑 */
const optionsFor = (color: ColorOption) => [...options.value].sort((a, b) => Number(b.colorId === color.id) - Number(a.colorId === color.id))
</script>

<template>
  <div class="bom-sku-cell">
    <template v-if="row.skuMode === 'FIXED'">
      <el-select v-if="editable" :model-value="fixedId" size="small" filterable clearable :loading="loading" placeholder="选物料颜色"
        :class="{ missing: !row.skus.length }" @visible-change="(on: boolean) => on && ensure()" @update:model-value="setFixed">
        <el-option v-for="k in options" :key="k.id" :value="k.id" :label="labelOf(k)" :disabled="k.status !== 1">
          <span class="opt">
            <span class="swatch" :style="{ background: k.colorHex ?? undefined }" />{{ labelOf(k) }}<span class="code dim">{{ k.code }}</span>
          </span>
        </el-option>
      </el-select>
      <span v-else-if="row.skus[0]">{{ bomLabel(row.skus[0]) }}</span>
      <span v-else class="danger">没配</span>
    </template>

    <template v-else-if="row.skuMode === 'BY_COLOR'">
      <el-popover v-if="editable" trigger="click" placement="bottom-start" :width="340" @show="ensure">
        <template #reference>
          <button type="button" class="summary" :title="missing ? `${missing} 个款色没配：点开挑` : `${BOM_SKU_MODE.BY_COLOR}：点开改`">
            <template v-for="(x, i) in byColor" :key="x.color.id">
              <template v-if="i">、</template>{{ x.color.name }}→<span v-if="x.sku">{{ bomLabel(x.sku) }}</span><span v-else class="danger">没配</span>
            </template>
            <template v-if="!byColor.length">款式还没有颜色</template>
          </button>
        </template>
        <div class="pop">
          <p class="pop-title">每个款色用哪个 SKU</p>
          <div v-for="x in byColor" :key="x.color.id" class="pop-row">
            <span class="pop-color"><span class="swatch" :style="{ background: x.color.hex ?? undefined }" />{{ x.color.name }}</span>
            <el-select :model-value="x.sku?.materialSkuId" size="small" filterable clearable :loading="loading" placeholder="选 SKU"
              :class="{ missing: !x.sku }" @update:model-value="(id: string | undefined) => setColor(x.color, id)">
              <el-option v-for="k in optionsFor(x.color)" :key="k.id" :value="k.id" :label="labelOf(k)" :disabled="k.status !== 1">
                <span class="opt">
                  <span class="swatch" :style="{ background: k.colorHex ?? undefined }" />{{ labelOf(k) }}<span class="code dim">{{ k.code }}</span>
                </span>
              </el-option>
            </el-select>
          </div>
        </div>
      </el-popover>
      <span v-else>
        <template v-for="(x, i) in byColor" :key="x.color.id"><template v-if="i">、</template>{{ x.color.name }}→{{ x.sku ? bomLabel(x.sku) : '没配' }}</template>
      </span>
    </template>

    <span v-else class="dim">{{ BOM_SKU_MODE[row.skuMode] }} · {{ row.skus.length }} 个 SKU<template v-if="editable">，点"改"配</template></span>
  </div>
</template>

<style scoped>
.bom-sku-cell {
  min-width: 0;
}

.bom-sku-cell .el-select {
  width: 100%;
}

.summary {
  max-width: 100%;
  padding: 0;
  overflow: hidden;
  font: inherit;
  color: var(--lm-ink);
  text-align: left;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: pointer;
  background: none;
  border: none;
  border-bottom: 1px dashed var(--lm-line-strong);
}

.summary:hover {
  color: var(--lm-accent);
}

.danger {
  color: var(--lm-danger-text);
}

.dim {
  color: var(--lm-muted);
}

.opt {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.opt .code {
  margin-left: 6px;
  font-size: 12px;
}

.swatch {
  flex: none;
  width: 12px;
  height: 12px;
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius-sm);
}

.pop-title {
  margin: 0 0 8px;
  font-size: 12px;
  color: var(--lm-muted);
}

.pop-row {
  display: grid;
  grid-template-columns: 100px minmax(0, 1fr);
  gap: 8px;
  align-items: center;
  margin-bottom: 6px;
}

.pop-color {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  overflow: hidden;
  font-size: 13px;
  white-space: nowrap;
}

.missing :deep(.el-select__wrapper) {
  box-shadow: 0 0 0 1px var(--lm-danger-line) inset;
}
</style>
