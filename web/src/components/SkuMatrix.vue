<script setup lang="ts">
import { computed, reactive, ref, toRaw, watch } from 'vue'
import { ElMessage } from 'element-plus'
import SkuMatrixRow from './SkuMatrixRow.vue'
import SkuMatrixSizeRow from './SkuMatrixSizeRow.vue'
import { formatQty } from '@/utils/format'
import { parseClipboard, parseQty, pasteSummary, planPasteAuto, type PasteCell } from '@/utils/matrixPaste'

/**
 * 颜色 × 尺码矩阵（docs/api/02 §4.1，架构 §10.2）：行是颜色、列是尺码，格子里是件数，右边和底下合计。
 * 尺码多（超过 12 个、又比颜色多，如 34 个号型的裤子）时行列转过来：行是尺码、列是颜色，全部尺码往下排开（RFC 025 §1）。
 * 左边的颜色（尺码）列、右边的合计列横着滚时不动。
 * 录单、订单详情（只读）、提变更、排单、生产单的尺码明细、登记回货都用它，行为一样：
 *
 *   <SkuMatrix v-model="block.qtys" :sizes="opt.sizes" :colors="opt.colors" :skus="opt.skus" />
 *   <SkuMatrix :model-value="qtyOf" :sizes :colors :skus readonly :sub="(id) => `排 ${sched[id]} · 回 ${ret[id]}`" />
 *   <SkuMatrix v-model="b.qtys" :sizes :colors :skus="cells" :max="maxOf" :error="overOf" />
 *
 * - v-model：{ 格子 id: 件数 }。格子 id 由调用方定，skus 里每格给一个（订单用款式 SKU id，排单用订单行 id）；
 *   0 和没填的一样，显示成空。改一格发一个新对象出去（不改传进来的那个）
 * - colors：行。orderable = false 的整行灰掉、不能填，悬停看 reason；skus：哪个颜色 × 尺码有格子、格子 id，
 *   status = 0（停用的 SKU）那一格灰掉。没有 SKU 的格子显示"—"
 * - max：每格的上限，超了标红、不截断（后端还会拦，1004）；error：调用方自己的检查（排单几个工厂块加起来超没超、
 *   变更改得比已排还少），返回一句话就标红并悬停显示，返回 null 是没问题。两个都标在格子上，不拦输入
 * - sub：每格下面的小字（"排 80 · 回 40""原 120 · 已排 80""新加"），没有返回 null
 * - 只收正整数：输入里有小数点、字母这些就不收（输入框回到原来的数），不四舍五入
 * - 粘贴 Excel（RFC 025 §1，规则在 utils/matrixPaste.ts）：复制一块格子粘进任意一格，带尺码、颜色表头的按名字对
 *   （Excel 里行是颜色还是尺码都行），不带的照屏幕上的样子从这一格往右往下填；没填进去的（停用、没有 SKU、不是整数）
 *   粘完一句话列出来。只粘一个数就替换这一格
 * - 键盘：回车、↓ 往下一格，Shift+回车、↑ 往上；光标在头尾时 ←、→ 到左右的格子；跳过不能填的格子。
 *   点进格子选中原来的数，直接敲就替换
 * - 插槽 #size-extra（参数 size）+ sizeExtraLabel：每个尺码多一格，如"按尺码填单价"。一般的排法是表头下面一行，
 *   转过来时是尺码后面一列：<template #size-extra="{ size }"><el-input-number v-model="prices[size]" /></template>
 */
export interface MatrixColor {
  id: string
  name: string
  code?: string | null
  hex?: string | null
  /** false：这个颜色不能下（整行灰掉）；不给 = 能下 */
  orderable?: boolean
  reason?: string | null
}

export interface MatrixCell {
  /** 格子 id，v-model 的键 */
  id: string
  colorId: string
  sizeCode: string
  /** 0 = 停用，格子灰掉；不给 = 启用 */
  status?: number
}

const props = withDefaults(
  defineProps<{
    modelValue: Record<string, number>
    sizes: string[]
    colors: MatrixColor[]
    skus: MatrixCell[]
    readonly?: boolean
    /** 每格的上限：{ 格子 id: 最多几件 } 或函数；没有上限的不给 */
    max?: Record<string, number> | ((id: string) => number | null | undefined)
    /** 调用方的检查：有问题返回一句话（格子标红、悬停显示） */
    error?: (id: string, qty: number) => string | null
    /** 每格下面的小字 */
    sub?: (id: string) => string | null
    /** 合计列、合计行的标题 */
    totalLabel?: string
    /** #size-extra 那一行（列）的标题 */
    sizeExtraLabel?: string
    /** 表体限高（默认 400px，约 10 行，超出表内滚动、表头/颜色列/合计行合计列钉住）；传 null 或 'none' 不限高 */
    maxHeight?: string | number | null
    /** 只读且全部为 0 时的提示 */
    emptyText?: string
  }>(),
  { readonly: false, max: undefined, error: undefined, sub: undefined, totalLabel: '合计', sizeExtraLabel: '', maxHeight: '400px', emptyText: '暂无数量' },
)

const emit = defineEmits<{ 'update:modelValue': [value: Record<string, number>] }>()

/** 每行只跟踪自己的响应式格子，敲一个键只改一列小计。 */
const quantities = reactive<Record<string, number>>({})
const columnTotals = reactive<Record<string, number>>({})
/** 每个颜色的合计：转过来的排法在底下一行显示（一般的排法每行自己算） */
const colorTotals = reactive<Record<string, number>>({})
const grandTotal = ref(0)
const cellMap = computed(() => new Map(props.skus.map((cell) => [`${cell.colorId}|${cell.sizeCode}`, cell])))
const cellsById = computed(() => new Map(props.skus.map((cell) => [cell.id, cell])))

/** 只读时这一格算不算有内容：件数 > 0，或小字（sub）有字（如已排、已回、清空） */
function cellHasContent(colorId: string, size: string): boolean {
  const cell = cellMap.value.get(`${colorId}|${size}`)
  if (!cell) return false
  if ((quantities[cell.id] ?? 0) > 0) return true
  const subText = props.sub?.(cell.id)
  return subText != null && subText !== ''
}

/** 只读时整行都是 0 或没有的颜色、整列都是 0 或没有的尺码不显示；编辑时照旧全显示（RFC 028 §0 #6） */
const displayColors = computed(() =>
  props.readonly ? props.colors.filter((c) => props.sizes.some((s) => cellHasContent(c.id, s))) : props.colors,
)
const displaySizes = computed(() =>
  props.readonly ? props.sizes.filter((s) => props.colors.some((c) => cellHasContent(c.id, s))) : props.sizes,
)
/** 尺码多：行列转过来 */
const transposed = computed(() => displaySizes.value.length > 12 && displaySizes.value.length > displayColors.value.length)
const containerStyle = computed(() => {
  if (props.maxHeight == null || props.maxHeight === '' || props.maxHeight === 'none') return undefined
  return { maxHeight: typeof props.maxHeight === 'number' ? `${props.maxHeight}px` : props.maxHeight }
})
let emitted: Record<string, number> | undefined
watch([() => props.modelValue, () => props.skus], ([value]) => {
  if (toRaw(value) === emitted && Object.keys(value).length === Object.keys(quantities).length && Object.entries(value).every(([key, qty]) => quantities[key] === qty)) { emitted = undefined; return }
  for (const key of Object.keys(quantities)) if (!(key in value)) delete quantities[key]
  for (const [key, qty] of Object.entries(value)) quantities[key] = Number.isSafeInteger(qty) && qty > 0 ? qty : 0
  for (const key of Object.keys(columnTotals)) delete columnTotals[key]
  for (const key of Object.keys(colorTotals)) delete colorTotals[key]
  grandTotal.value = 0
  for (const cell of props.skus) {
    const qty = quantities[cell.id] ?? 0
    columnTotals[cell.sizeCode] = (columnTotals[cell.sizeCode] ?? 0) + qty
    colorTotals[cell.colorId] = (colorTotals[cell.colorId] ?? 0) + qty
    grandTotal.value += qty
  }
}, { immediate: true, deep: true })
/** 改几格，发一次新对象出去 */
function setCells(updates: Record<string, number>) {
  let touched = false
  for (const [id, value] of Object.entries(updates)) {
    const cell = cellsById.value.get(id)
    if (!cell) continue
    const delta = value - (quantities[id] ?? 0)
    quantities[id] = value
    columnTotals[cell.sizeCode] = (columnTotals[cell.sizeCode] ?? 0) + delta
    colorTotals[cell.colorId] = (colorTotals[cell.colorId] ?? 0) + delta
    grandTotal.value += delta
    touched = true
  }
  if (!touched) return
  emitted = { ...quantities }
  emit('update:modelValue', emitted)
}
function updateCell(id: string, value: number) {
  setCells({ [id]: value })
}

// ---------- 粘贴、键盘（RFC 025 §1） ----------
const tableRef = ref<HTMLTableElement>()
/** 点进格子选中原来的数：focus 时选中，紧跟着的那次 mouseup 不让浏览器把选中改成光标 */
let justFocused: HTMLInputElement | null = null
function inputAt(target: EventTarget | null): { el: HTMLInputElement; r: number; c: number } | null {
  if (props.readonly || !(target instanceof HTMLInputElement) || !target.classList.contains('qty-input')) return null
  const r = Number(target.dataset.r)
  const c = Number(target.dataset.c)
  return Number.isInteger(r) && Number.isInteger(c) ? { el: target, r, c } : null
}
function pasteCell(r: number, c: number): PasteCell {
  const color = props.colors[r]
  const size = props.sizes[c]
  const cell = color && size !== undefined ? cellMap.value.get(`${color.id}|${size}`) : undefined
  if (!color || !cell) return null
  if (color.orderable === false) return { reason: color.reason ?? '这个颜色不能下' }
  if (cell.status === 0) return { reason: '这个 SKU 已停用' }
  return { id: cell.id }
}
function onPaste(event: ClipboardEvent) {
  const at = inputAt(event.target)
  if (!at) return
  const text = event.clipboardData?.getData('text/plain') ?? ''
  const rows = parseClipboard(text)
  if (!rows) {
    // 一个数：替换这一格（1,200 这种也认）；不是数的交给输入框，照常不收
    const qty = parseQty(text)
    const cell = pasteCell(at.r, at.c)
    if (qty === null || !text.trim() || !cell || 'reason' in cell) return
    event.preventDefault()
    setCells({ [cell.id]: qty })
    at.el.value = qty ? String(qty) : ''
    return
  }
  event.preventDefault()
  const plan = planPasteAuto({ sizes: props.sizes, colors: props.colors, cellAt: pasteCell }, rows, at, transposed.value)
  setCells(plan.updates)
  const summary = pasteSummary(plan)
  if (summary.ok) ElMessage.success(summary.text)
  else ElMessage({ type: 'warning', message: summary.text, duration: 8000, showClose: true })
}
function findInput(r: number, c: number, dr: number, dc: number): HTMLInputElement | null {
  for (let i = r + dr, j = c + dc; i >= 0 && i < props.colors.length && j >= 0 && j < props.sizes.length; i += dr, j += dc) {
    const el = tableRef.value?.querySelector<HTMLInputElement>(`input.qty-input[data-r="${i}"][data-c="${j}"]`)
    if (el) return el
  }
  return null
}
function onKeydown(event: KeyboardEvent) {
  const at = inputAt(event.target)
  if (!at || event.isComposing || event.altKey || event.ctrlKey || event.metaKey) return
  justFocused = null
  const { selectionStart: start, selectionEnd: end, value } = at.el
  const whole = start === 0 && end === value.length
  let dr = 0
  let dc = 0
  if (event.key === 'Enter') {
    // 别让外面的表单当成提交
    event.preventDefault()
    dr = event.shiftKey ? -1 : 1
  } else if (event.key === 'ArrowDown') dr = 1
  else if (event.key === 'ArrowUp') dr = -1
  else if (event.key === 'ArrowLeft' && (whole || end === 0)) dc = -1
  else if (event.key === 'ArrowRight' && (whole || start === value.length)) dc = 1
  else return
  // r 是第几个颜色、c 是第几个尺码；转过来的排法里往下是下一个尺码、往右是下一个颜色
  if (transposed.value) [dr, dc] = [dc, dr]
  const next = findInput(at.r, at.c, dr, dc)
  if (!next) return
  event.preventDefault()
  next.focus()
}
function onFocusIn(event: FocusEvent) {
  const at = inputAt(event.target)
  if (!at) return
  at.el.select()
  justFocused = at.el
}
function onMouseUp(event: MouseEvent) {
  if (justFocused && event.target === justFocused) event.preventDefault()
  justFocused = null
}
</script>

<template>
  <p v-if="readonly && (!displayColors.length || !displaySizes.length)" class="matrix-empty dim">{{ emptyText }}</p>
  <div v-else class="sku-matrix" :class="{ transposed }" :style="containerStyle">
    <table ref="tableRef" @paste="onPaste" @keydown="onKeydown" @focusin="onFocusIn" @mouseup="onMouseUp">
      <template v-if="!transposed">
        <thead>
          <tr>
            <th class="head-col">颜色 \ 尺码</th>
            <th v-for="size in displaySizes" :key="size" class="num">{{ size }}</th>
            <th class="num total-col end-col">{{ totalLabel }}</th>
          </tr>
          <tr v-if="$slots['size-extra']" class="extra-row">
            <td class="head-col dim">{{ sizeExtraLabel }}</td>
            <td v-for="size in displaySizes" :key="size" class="extra-col"><slot name="size-extra" :size="size" /></td>
            <td class="end-col" />
          </tr>
        </thead>
        <tbody>
          <SkuMatrixRow v-for="(color, r) in displayColors" :key="color.id" :color="color" :row="r" :sizes="displaySizes" :cells="cellMap" :quantities="quantities" :readonly="readonly" :max="max" :error="error" :sub="sub" @change="updateCell" />
        </tbody>
        <tfoot>
          <tr>
            <td class="head-col">{{ totalLabel }}</td>
            <td v-for="size in displaySizes" :key="size" class="num total-col">{{ formatQty(columnTotals[size] ?? 0) }}</td>
            <td class="num total-col end-col grand">{{ formatQty(grandTotal) }}</td>
          </tr>
        </tfoot>
      </template>
      <template v-else>
        <thead>
          <tr>
            <th class="head-col">尺码 \ 颜色</th>
            <th v-if="$slots['size-extra']" class="extra-col">{{ sizeExtraLabel }}</th>
            <th v-for="color in displayColors" :key="color.id" class="num color-th" :class="{ off: color.orderable === false }" :title="color.orderable === false ? color.reason ?? '这个颜色不能下' : undefined">
              <span class="swatch" :style="{ background: color.hex ?? undefined }" />{{ color.name }}<span v-if="color.code" class="code dim">{{ color.code }}</span>
            </th>
            <th class="num total-col end-col">{{ totalLabel }}</th>
          </tr>
        </thead>
        <tbody>
          <SkuMatrixSizeRow v-for="(size, c) in displaySizes" :key="size" :size="size" :column="c" :colors="displayColors" :cells="cellMap" :quantities="quantities" :readonly="readonly" :total="columnTotals[size] ?? 0" :max="max" :error="error" :sub="sub" @change="updateCell">
            <template v-if="$slots['size-extra']" #extra><slot name="size-extra" :size="size" /></template>
          </SkuMatrixSizeRow>
        </tbody>
        <tfoot>
          <tr>
            <td class="head-col">{{ totalLabel }}</td>
            <td v-if="$slots['size-extra']" class="extra-col" />
            <td v-for="color in displayColors" :key="color.id" class="num total-col">{{ formatQty(colorTotals[color.id] ?? 0) }}</td>
            <td class="num total-col end-col grand">{{ formatQty(grandTotal) }}</td>
          </tr>
        </tfoot>
      </template>
    </table>
  </div>
</template>

<style scoped>
.matrix-empty {
  padding: 12px 0;
  font-size: 12.5px;
}

.sku-matrix {
  overflow: auto;
}

:deep(table) {
  min-width: 100%;
  font-size: 12.5px;
  border-collapse: separate;
  border-spacing: 0;
  border-top: 1px solid var(--lm-line-soft);
  border-left: 1px solid var(--lm-line-soft);
}

/* separate + 只画右、下两条：上下左右 sticky 滚动时边线跟着走（collapse 的边线留在原地） */
:deep(th),
:deep(td) {
  padding: 4px 6px;
  text-align: right;
  border-right: 1px solid var(--lm-line-soft);
  border-bottom: 1px solid var(--lm-line-soft);
}

:deep(thead) {
  position: sticky;
  top: 0;
  z-index: 3;
}

:deep(thead tr:first-child th) {
  box-shadow: inset 0 1px 0 var(--lm-line-soft);
}

:deep(thead .extra-row td) {
  background: var(--lm-paper);
}

:deep(tfoot) {
  position: sticky;
  bottom: 0;
  z-index: 3;
}

:deep(th) {
  font-weight: 500;
  color: var(--lm-muted);
  white-space: nowrap;
  background: var(--lm-subtle);
}

/* 左边的颜色（转过来时是尺码）列：按内容收窄，横滚不动 */
:deep(.head-col) {
  position: sticky;
  left: 0;
  z-index: 2;
  width: 1%;
  padding-right: 10px;
  text-align: left;
  white-space: nowrap;
  background: var(--lm-paper);
  box-shadow: inset 1px 0 0 var(--lm-line-soft);
}

:deep(thead .head-col),
:deep(tfoot .head-col) {
  z-index: 4;
  background: var(--lm-subtle);
}

/* 右边的合计列：横滚不动 */
:deep(.end-col) {
  position: sticky;
  right: 0;
  z-index: 2;
  width: 1%;
  background: var(--lm-subtle);
  box-shadow: inset 1px 0 0 var(--lm-line);
}

:deep(thead .end-col) {
  z-index: 4;
}

:deep(tfoot .end-col) {
  z-index: 4;
  box-shadow:
    inset 1px 0 0 var(--lm-line),
    inset 0 1px 0 var(--lm-line);
}

:deep(.swatch) {
  display: inline-block;
  width: 10px;
  height: 10px;
  margin-right: 5px;
  vertical-align: -1px;
  background: var(--lm-sunken);
  border: 1px solid var(--lm-line);
  border-radius: 3px;
}

:deep(.code) {
  margin-left: 4px;
  font-size: 11.5px;
}

:deep(.reason) {
  display: block;
  margin-top: 2px;
  font-size: 11px;
  color: var(--lm-danger-text);
  white-space: normal;
}

:deep(tr.off td),
:deep(td.off),
:deep(th.off) {
  color: var(--lm-faint);
  background: var(--lm-subtle);
}

:deep(.color-th) {
  min-width: 96px;
  text-align: center;
}

/* 转过来时颜色只有几列：按内容宽，不撑满一行（撑满了输入框拉得老长）；输入框给定宽（百分比宽会把表格撑到一整行） */
.transposed :deep(table) {
  min-width: 0;
}

.transposed :deep(.qty-input) {
  width: calc(7ch + 12px);
}

/* 两头那列的 width: 1% 是满宽表格里"按内容收窄"的写法，按内容宽的表格里会把表格撑满，去掉 */
.transposed :deep(.head-col),
.transposed :deep(.end-col) {
  width: auto;
}

:deep(.cell) {
  min-width: 52px;
  vertical-align: top;
}

:deep(.cell.stopped) {
  background: var(--lm-subtle);
}

/* 放得下 5 位数；6、7 位时 SkuMatrixCell 按位数加宽 */
:deep(.qty-input) {
  width: 100%;
  min-width: calc(5ch + 12px);
  height: 26px;
  padding: 0 5px;
  font-size: 12.5px;
  color: var(--lm-ink);
  text-align: right;
  background: var(--lm-paper);
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius-sm);
  outline: none;
}

:deep(.qty-input:focus) {
  border-color: var(--lm-accent);
}

:deep(.cell.bad .qty-input),
:deep(.cell.bad .qty-text) {
  color: var(--lm-danger-text);
}

:deep(.cell.bad .qty-input) {
  background: var(--lm-danger-bg);
  border-color: var(--lm-danger-line);
}

:deep(.cell.bad) {
  background: var(--lm-danger-bg);
}

:deep(.qty-text) {
  display: block;
  line-height: 20px;
}

:deep(.sub) {
  display: block;
  margin-top: 2px;
  font-size: 11px;
  line-height: 1.2;
  color: var(--lm-faint);
  white-space: nowrap;
}

:deep(.cell.bad .sub) {
  color: var(--lm-danger-text);
}

:deep(.total-col) {
  font-weight: 600;
  background: var(--lm-subtle);
}

:deep(tfoot td) {
  font-weight: 600;
  background: var(--lm-subtle);
  box-shadow: inset 0 1px 0 var(--lm-line);
}

:deep(tfoot .head-col) {
  box-shadow:
    inset 1px 0 0 var(--lm-line-soft),
    inset 0 1px 0 var(--lm-line);
}

:deep(.grand) {
  color: var(--lm-ink);
}

:deep(.extra-col) {
  vertical-align: top;
  text-align: left;
}

/* 按尺码的单价框：数字和上面的尺码表头、下面的件数一样靠右（Element 默认居中） */
:deep(.extra-col .el-input-number .el-input__inner) {
  text-align: right;
}
</style>
