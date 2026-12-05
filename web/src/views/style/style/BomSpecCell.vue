<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { ColorOption, MaterialGroupPickSku } from '@/types/basic'
import type { BomItem, BomSku, BomSkuMode } from '@/types/techpack'
import { formatPrice } from '@/utils/format'
import { applyRangeSelection, distinctEnabledSpecs } from './bomSizeSku'
import { applySpecSwapToRow, specSegments, type SpecRulerTick } from './bomTable'

/**
 * 物料清单的"规格"一格（RFC 030 §2）：
 * - 固定 / 随款色：显示配到 SKU 的规格；多个颜色规格不同写 "a / b"；无规格写 "—"
 * - 随尺码 / 随款色和尺码：按规格分段显示（超 2 截自动压成"…等 N 个码"，悬停看全文），下面一条固定宽小刻度；
 *   只有一段时只写规格、不画刻度
 * - 可编辑且物料有 2 个及以上启用规格时，点开"各码规格"弹层，支持单码改和按住 Shift 连选后批量换规格
 */
const props = defineProps<{
  row: BomItem
  sizes: string[]
  baseSize: string
  colors: ColorOption[]
  editable: boolean
  canSeeCost?: boolean
  partLabel?: string
  cachedSkus?: MaterialGroupPickSku[]
  load: (materialId: string) => Promise<MaterialGroupPickSku[]>
}>()

const emit = defineEmits<{
  change: [payload: { skuMode: BomSkuMode; skus: BomSku[] }]
}>()

const display = computed(() => specSegments(props.row, props.sizes))

const localSkus = ref<MaterialGroupPickSku[] | null>(null)
const loading = ref(false)
const popoverOpen = ref(false)
const materialSkus = computed(() => props.cachedSkus ?? localSkus.value)
const specOptions = computed(() => distinctEnabledSpecs(materialSkus.value ?? []))
const knownSingleSpec = computed(() => materialSkus.value != null && specOptions.value.length < 2)
const canOpen = computed(() => props.editable && props.sizes.length > 0 && !knownSingleSpec.value)
/** 弹层打开期间保持挂载，避免首次加载发现单规格时弹层突然消失 */
const showPopover = computed(() => popoverOpen.value || canOpen.value)

watch(
  () => props.row.materialId,
  () => {
    localSkus.value = null
    clearSelection()
  },
)

async function ensureLoaded() {
  if (materialSkus.value || loading.value) return
  loading.value = true
  try {
    localSkus.value = await props.load(props.row.materialId)
  } catch {
    localSkus.value = []
  } finally {
    loading.value = false
  }
}

// ---------- 按码勾选（Shift 连选，复用 applyRangeSelection） ----------
const checkedSizes = ref<string[]>([])
const lastCheckedSize = ref<string | null>(null)
const batchSpec = ref<string | null>(null)

const allChecked = computed(() => props.sizes.length > 0 && props.sizes.every((sz) => checkedSizes.value.includes(sz)))
const someChecked = computed(() => checkedSizes.value.length > 0 && !allChecked.value)

let pendingShift = false
let sawShiftTrigger = false

function captureShift(event: MouseEvent | KeyboardEvent) {
  if (event.type === 'keydown' && (event as KeyboardEvent).key !== ' ') return
  if (event.type === 'mousedown' || event.type === 'keydown') {
    pendingShift = event.shiftKey
    sawShiftTrigger = true
  } else if (event.type === 'click') {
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

function clearSelection() {
  checkedSizes.value = []
  lastCheckedSize.value = null
  batchSpec.value = null
  pendingShift = false
  sawShiftTrigger = false
}

function onPopoverShow() {
  popoverOpen.value = true
  clearSelection()
  void ensureLoaded()
}

function onPopoverAfterLeave() {
  popoverOpen.value = false
}

function toggleAll(checked: boolean | string | number) {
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

/** 某个尺码当前显示的规格值（单码下拉用） */
function currentSpecsForSize(sizeCode: string): string[] {
  const list =
    props.row.skuMode === 'BY_SIZE' || props.row.skuMode === 'BY_COLOR_SIZE'
      ? props.row.skus.filter((s) => s.sizeCode === sizeCode)
      : props.row.skus
  const seen = new Set<string>()
  const out: string[] = []
  for (const s of list) {
    const sp = (s.skuSpec ?? '').trim()
    if (!seen.has(sp)) {
      seen.add(sp)
      out.push(sp)
    }
  }
  return out
}

function specValueOf(sizeCode: string): string | undefined {
  const specs = currentSpecsForSize(sizeCode)
  if (specs.length === 1 && specs[0]) return specs[0]
  return undefined
}

function specPlaceholderOf(sizeCode: string): string {
  const specs = currentSpecsForSize(sizeCode)
  if (!specs.length) return '没配'
  if (specs.length > 1) return '各色不同'
  return '选规格'
}

/** 某个尺码配料上单独的单价（有多个颜色时取第一个颜色的或行上的） */
function sizePriceOf(sizeCode: string): number | null {
  const firstColorId = props.colors[0]?.id ?? null
  const list =
    props.row.skuMode === 'BY_SIZE' || props.row.skuMode === 'BY_COLOR_SIZE'
      ? props.row.skus.filter((s) => s.sizeCode === sizeCode)
      : props.row.skus
  const hit =
    list.find((s) => s.colorId == null || s.colorId === firstColorId) ??
    list[0]
  // 配料没有单独单价的码用行上的价（和核价一样），不显示成「—」
  return hit?.refPrice ?? props.row.refPrice ?? null
}

/** 下拉选项：启用的规格 + 当前已配但停用的规格（避免显示成空） */
function rowSpecOptions(sizeCode: string): { value: string; disabled: boolean }[] {
  const enabled = new Set(specOptions.value)
  const items = specOptions.value.map((value) => ({ value, disabled: false }))
  const cur = specValueOf(sizeCode)
  if (cur && !enabled.has(cur)) {
    items.push({ value: cur, disabled: true })
  }
  return items
}

function applySwap(targetSizes: string[], targetSpec: string | null | undefined, isBatch: boolean) {
  if (!targetSpec || !materialSkus.value) return
  const res = applySpecSwapToRow({
    row: props.row,
    sizes: props.sizes,
    colors: props.colors,
    materialSkus: materialSkus.value,
    targetSizes,
    targetSpec,
  })
  if (!res.ok && res.message) {
    ElMessage({ type: 'warning', message: res.message, duration: 8000, showClose: true })
  } else if (isBatch && res.message) {
    ElMessage.success(res.message)
  }
  if (res.updatedCount > 0) {
    emit('change', { skuMode: res.skuMode, skus: res.skus })
  }
  if (isBatch) clearSelection()
}

function onSingleSpec(sizeCode: string, value: string | undefined) {
  if (!value) return
  applySwap([sizeCode], value, false)
}

function onBatchSpec(value: string | null) {
  if (!value || !checkedSizes.value.length) return
  applySwap([...checkedSizes.value], value, true)
}

function tickClass(tick: SpecRulerTick): string {
  if (tick.kind === 'missing') return 'tick-missing'
  if (tick.kind === 'mixed') return 'tick-mixed'
  if (tick.kind === 'none') return 'tick-none'
  return `tick-t${tick.toneIndex % 3}`
}

const showPriceCol = computed(() => Boolean(props.canSeeCost) && props.sizes.some((sz) => sizePriceOf(sz) != null))
</script>

<template>
  <div class="bom-spec-cell">
    <el-popover
      v-if="showPopover"
      trigger="click"
      placement="bottom-start"
      :width="360"
      popper-class="bom-spec-popover"
      @show="onPopoverShow"
      @after-leave="onPopoverAfterLeave"
    >
      <template #reference>
        <button type="button" class="spec-trigger" :title="display.mode === 'segmented' ? `${display.text}（点开按码改规格）` : '点开按码改规格'">
          <template v-if="display.mode === 'simple'">
            <span class="spec-simple" :class="{ danger: display.kind === 'missing', dim: display.kind === 'none' || display.kind === 'mixed' }">{{ display.text }}</span>
            <span v-if="specOptions.length >= 2 && (row.skuMode === 'FIXED' || row.skuMode === 'BY_COLOR')" class="spec-more">按码配</span>
          </template>
          <template v-else>
            <div class="spec-segs">
              <template v-for="(seg, idx) in display.segments" :key="`${seg.kind}-${seg.label}-${idx}`">
                <span class="seg-label" :class="{ danger: seg.kind === 'missing', dim: seg.kind === 'mixed' || seg.kind === 'none' }">{{ seg.label }}</span>
                <span class="seg-runs code" :title="seg.runsFull">{{ seg.runsText }}</span>
              </template>
            </div>
            <div class="spec-ruler" :class="{ dense: display.ticks.length > 16 }" aria-hidden="true">
              <i v-for="t in display.ticks" :key="t.sizeCode" class="tick" :class="tickClass(t)" :title="t.title" />
            </div>
          </template>
        </button>
      </template>

      <div class="spec-pop">
        <div class="spec-pop-head">
          <div class="spec-pop-title" :title="`${partLabel ? `${partLabel} · ` : ''}${row.materialName} — 各码规格`">
            <template v-if="partLabel">{{ partLabel }} · </template>{{ row.materialName }} — 各码规格
          </div>
          <div v-if="!loading && specOptions.length >= 2" class="spec-pop-tools">
            <el-checkbox
              :model-value="allChecked"
              :indeterminate="someChecked"
              @update:model-value="toggleAll"
            >
              全选
            </el-checkbox>
            <template v-if="checkedSizes.length">
              <span class="dim small">已勾 {{ checkedSizes.length }} 个码</span>
              <span class="gap" />
              <span class="small">换成</span>
              <el-select
                :model-value="batchSpec"
                size="small"
                filterable
                placeholder="选规格"
                class="batch-spec-sel"
                @update:model-value="(v: string | null) => onBatchSpec(v)"
              >
                <el-option v-for="sp in specOptions" :key="sp" :label="sp" :value="sp" />
              </el-select>
            </template>
          </div>
        </div>

        <div v-if="loading" class="spec-pop-state dim">加载规格中…</div>
        <div v-else-if="specOptions.length < 2" class="spec-pop-state dim">这个物料没有多个规格</div>
        <template v-else>
          <div class="spec-pop-scroll">
            <table class="spec-pop-table">
              <tbody>
                <tr v-for="sz in sizes" :key="sz" :class="{ base: sz === baseSize }">
                  <td class="col-chk">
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
                  <td class="col-sz">
                    <span class="code">{{ sz }}</span>
                    <small v-if="sz === baseSize" class="base-tag">基码</small>
                  </td>
                  <td class="col-sel">
                    <el-select
                      :model-value="specValueOf(sz)"
                      size="small"
                      filterable
                      :placeholder="specPlaceholderOf(sz)"
                      @update:model-value="(v: string | undefined) => onSingleSpec(sz, v)"
                    >
                      <el-option
                        v-for="opt in rowSpecOptions(sz)"
                        :key="opt.value"
                        :label="opt.disabled ? `${opt.value}（已停用）` : opt.value"
                        :value="opt.value"
                        :disabled="opt.disabled"
                      />
                    </el-select>
                  </td>
                  <td v-if="showPriceCol" class="col-price num dim small">
                    {{ sizePriceOf(sz) == null ? '—' : formatPrice(sizePriceOf(sz)) }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="spec-pop-foot dim">按住 Shift 连选</div>
        </template>
      </div>
    </el-popover>

    <div v-else class="spec-readonly">
      <template v-if="display.mode === 'simple'">
        <span :class="{ danger: display.kind === 'missing', dim: display.kind === 'none' || display.kind === 'mixed' }">{{ display.text }}</span>
      </template>
      <template v-else>
        <div class="spec-segs">
          <template v-for="(seg, idx) in display.segments" :key="`${seg.kind}-${seg.label}-${idx}`">
            <span class="seg-label" :class="{ danger: seg.kind === 'missing', dim: seg.kind === 'mixed' || seg.kind === 'none' }">{{ seg.label }}</span>
            <span class="seg-runs code" :title="seg.runsFull">{{ seg.runsText }}</span>
          </template>
        </div>
        <div class="spec-ruler" :class="{ dense: display.ticks.length > 16 }" aria-hidden="true">
          <i v-for="t in display.ticks" :key="t.sizeCode" class="tick" :class="tickClass(t)" :title="t.title" />
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.bom-spec-cell {
  min-width: 0;
}

.spec-trigger {
  display: block;
  width: 100%;
  padding: 2px 4px;
  margin: -2px -4px;
  font: inherit;
  color: inherit;
  text-align: left;
  cursor: pointer;
  background: none;
  border: 0;
  border-radius: var(--lm-radius-sm);
  transition: background 0.12s var(--lm-ease);
}

.spec-trigger:hover {
  background: var(--lm-accent-bg);
}

.spec-more {
  margin-left: 6px;
  font-size: 11.5px;
  color: var(--lm-accent);
}

.spec-segs {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: 0 8px;
  align-items: baseline;
  font-size: 12px;
  line-height: 18px;
}

.seg-label {
  white-space: nowrap;
}

.seg-runs {
  overflow: hidden;
  color: var(--lm-muted);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.spec-ruler {
  display: flex;
  gap: 2px;
  width: 128px;
  max-width: 100%;
  margin-top: 4px;
}

.spec-ruler.dense {
  gap: 1px;
}

.spec-ruler .tick {
  flex: 1 1 0;
  min-width: 0;
  height: 5px;
  border-radius: 1px;
}

.spec-ruler .tick-t0 {
  background: var(--lm-accent);
}

.spec-ruler .tick-t1 {
  background: var(--el-color-primary-light-3);
}

.spec-ruler .tick-t2 {
  background: var(--el-color-primary-light-5);
}

.spec-ruler .tick-missing {
  background: var(--lm-danger-text);
}

.spec-ruler .tick-mixed {
  background: var(--lm-pending-line);
}

.spec-ruler .tick-none {
  background: var(--lm-sunken);
}

.danger {
  color: var(--lm-danger-text);
}

.dim {
  color: var(--lm-muted);
}

.small {
  font-size: 12px;
}

.gap {
  flex: 1;
}

.spec-pop {
  display: flex;
  flex-direction: column;
  margin: -4px;
}

.spec-pop-head {
  position: sticky;
  top: 0;
  z-index: 2;
  padding: 2px 4px 8px;
  background: var(--lm-paper);
  border-bottom: 1px solid var(--lm-line-soft);
}

.spec-pop-title {
  overflow: hidden;
  font-size: 12.5px;
  font-weight: 500;
  color: var(--lm-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.spec-pop-tools {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  margin-top: 6px;
}

.batch-spec-sel {
  width: 112px;
}

.spec-pop-state {
  padding: 12px 4px;
  font-size: 12.5px;
}

.spec-pop-scroll {
  max-height: 280px;
  overflow-y: auto;
}

.spec-pop-table {
  width: 100%;
  border-collapse: collapse;
}

.spec-pop-table td {
  padding: 4px 4px;
  vertical-align: middle;
  border-bottom: 1px solid var(--lm-line-soft);
}

.spec-pop-table tr:last-child td {
  border-bottom: 0;
}

.spec-pop-table tr.base td {
  background: var(--lm-accent-bg);
}

.col-chk {
  width: 24px;
}

.check-wrap {
  display: inline-flex;
  align-items: center;
}

.col-sz {
  width: 88px;
  white-space: nowrap;
}

.base-tag {
  margin-left: 4px;
  font-size: 11px;
  color: var(--lm-accent-2);
}

.col-sel .el-select {
  width: 100%;
}

.col-price {
  width: 56px;
  white-space: nowrap;
}

.spec-pop-foot {
  padding: 6px 4px 0;
  font-size: 11.5px;
  border-top: 1px solid var(--lm-line-soft);
}
</style>
