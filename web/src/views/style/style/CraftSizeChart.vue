<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { techPackApi } from '@/api/techpack'
import { useLatestRequest } from '@/composables/useLatestRequest'
import type { SizePartOption, SizePartSuggest } from '@/types/techpack'
import { inList, useLastChoices } from '@/utils/lastChoices'
import { fmtTol, parseSizeValue, parseTol } from './craftTol'
import {
  analyzeSizeChart,
  joinSplit,
  normPartName,
  pruneSplits,
  runsFor,
  splitRun,
  visibleReadonlySizes,
  type CraftDraftRow,
  type SizeCellRun,
} from './craftRuns'

/**
 * 工艺单尺寸表（docs/api/01-资料包.md §4.3 第 3 条，RFC 033 §3.2、§3.3、§3.5）：
 * - 草稿：每格输入框、回车往下走（合并格跳到下面），挨着一样的数合成一格（横排左右、竖排上下），
 *   悬停出"拆开"，拆开过数还一样的出"合并"；离开一格才重新合，输入中途不跳焦
 * - 勾"一样的数合成一格"（默认勾、不存）；横排/竖排切换（超过 8 码默认竖排，切了用 lastChoices 记在本机）
 * - 第一列固定、码多了横着滚；基码那一格标底色；空格标黄（只算填了一部分的码）；不对的标红；
 *   沿用上一码的浅色；和导入前不一样的褐色、悬停看原来的数；不在尺码组里的码标红"不在尺码组里"
 * - 只读：整列空着的码不显示，照样合并，不出输入框
 */
const props = withDefaults(
  defineProps<{
    packId: string
    sizes: string[]
    baseSize: string
    sizeGroupName?: string
    extraSizes?: string[]
    disabled?: boolean
  }>(),
  { sizeGroupName: '', extraSizes: () => [], disabled: false },
)

const rows = defineModel<CraftDraftRow[]>({ required: true })

let keySeq = 0
const nextKey = () => `part-${++keySeq}`

const rootRef = ref<HTMLElement>()

// ---------- 合并开关 & 横竖排切换（超过 8 个码默认竖排，切了记在本机） ----------
const mergeOn = ref(true)
const orientBucket = computed(() => (props.sizes.length > 8 ? 'craft-orient:v' : 'craft-orient:h'))
const lastOrient = useLastChoices(orientBucket)
const orientState = reactive<{ orient: 'H' | 'V' }>({ orient: props.sizes.length > 8 ? 'V' : 'H' })
const ORIENT_OPTIONS = [
  { label: '尺码横排', value: 'H' },
  { label: '尺码竖排', value: 'V' },
]

watch(
  () => props.sizes.length > 8,
  (many) => {
    orientState.orient = many ? 'V' : 'H'
    void lastOrient.restore(orientState, { orient: inList(() => ['H', 'V']) })
  },
  { immediate: true },
)

function onOrientChange(val: 'H' | 'V') {
  clearEditing()
  orientState.orient = val
  lastOrient.save(orientState, ['orient'])
}

const isVertical = computed(() => orientState.orient === 'V')

// ---------- 显示哪些尺码 & 统计 ----------
const extraSet = computed(() => {
  const inGroup = new Set(props.sizes)
  return new Set((props.extraSizes ?? []).filter((s) => !inGroup.has(s)))
})

const displaySizes = computed(() => {
  if (props.disabled) return visibleReadonlySizes(rows.value, props.sizes)
  return [...props.sizes, ...extraSet.value]
})

const analysis = computed(() => analyzeSizeChart(rows.value, props.sizes))
const emptyInGroup = computed(() => props.sizes.filter((s) => analysis.value.emptySizes.has(s)))
const hasBadTol = computed(() => rows.value.some((r) => !!r.tolBadText))

// ---------- 离开一格再重新合：聚焦某行期间冻结该行的合并段结构 ----------
const focusedRowIdx = ref<number | null>(null)
const frozenRowRuns = ref<SizeCellRun[] | null>(null)
const editingCellId = ref<string | null>(null)
const editingCellText = ref('')
const editingTolKey = ref<string | null>(null)
const editingTolText = ref('')

let mouseDown = false
let pendingPruneIdx: number | null = null

function onWindowMouseDown() {
  mouseDown = true
}

function onWindowMouseUp() {
  mouseDown = false
  if (pendingPruneIdx != null) {
    setTimeout(() => {
      flushPendingCommit()
    }, 0)
  }
}

onMounted(() => {
  window.addEventListener('mousedown', onWindowMouseDown)
  window.addEventListener('mouseup', onWindowMouseUp)
})
onBeforeUnmount(() => {
  window.removeEventListener('mousedown', onWindowMouseDown)
  window.removeEventListener('mouseup', onWindowMouseUp)
  clearTimeout(flashTimer)
  clearTimeout(partSearchTimer)
})

function clearEditing() {
  focusedRowIdx.value = null
  frozenRowRuns.value = null
  editingCellId.value = null
  editingCellText.value = ''
  editingTolKey.value = null
  editingTolText.value = ''
  pendingPruneIdx = null
}

watch([() => props.packId, () => rows.value], () => {
  clearEditing()
})

function pruneRow(ri: number) {
  const row = rows.value[ri]
  if (!row) return
  row.splits = pruneSplits(row, displaySizes.value)
}

function flushPendingCommit() {
  if (pendingPruneIdx == null) return
  const idx = pendingPruneIdx
  pendingPruneIdx = null
  const active = document.activeElement as HTMLElement | null
  const inGrid = active && rootRef.value?.contains(active) && active.dataset?.r0 != null
  const coords: [number, number] | null = inGrid ? [Number(active.dataset.r0), Number(active.dataset.c0)] : null
  pruneRow(idx)
  if (focusedRowIdx.value === idx) {
    focusedRowIdx.value = null
    frozenRowRuns.value = null
    editingCellId.value = null
    editingCellText.value = ''
  }
  if (coords) {
    void nextTick(() => focusAt(coords[0], coords[1]))
  }
}

/** 每行的合并段；正在编辑的那一行保持聚焦时的段跨度，避免敲字中途跳焦 */
const rowRuns = computed<SizeCellRun[][]>(() =>
  rows.value.map((row, ri) => {
    if (!props.disabled && focusedRowIdx.value === ri && frozenRowRuns.value) {
      return frozenRowRuns.value.map((run) => {
        const s0 = run.sizes[0]
        return { ...run, value: s0 != null && row.values[s0] != null ? row.values[s0]! : null }
      })
    }
    return runsFor(row, displaySizes.value, mergeOn.value, extraSet.value)
  }),
)

/** 竖排时按 (rowIdx, sizeIdx) 快速取合并段起点 */
const verticalRunStart = computed(() =>
  rowRuns.value.map((runs) => {
    const map = new Map<number, SizeCellRun>()
    for (const run of runs) map.set(run.from, run)
    return map
  }),
)

function cellKey(row: CraftDraftRow, run: SizeCellRun) {
  return `${row._key ?? row.part}|${run.from}|${run.to}`
}

function cellDisplayText(row: CraftDraftRow, run: SizeCellRun): string {
  const id = cellKey(row, run)
  if (editingCellId.value === id) return editingCellText.value
  const s0 = run.sizes[0]
  if (s0 != null && row.bad?.[s0]) return row.bad[s0]!
  return run.value == null ? '' : String(run.value)
}

function onCellFocus(ri: number, run: SizeCellRun, event: FocusEvent) {
  const targetEl = event.target as HTMLInputElement | null
  const prevPrune = pendingPruneIdx
  if (prevPrune != null) {
    pendingPruneIdx = null
    pruneRow(prevPrune)
  }
  const row = rows.value[ri]
  if (!row) return

  // 每次聚焦一格（包括同行内切格）按当前最新值重算合并段并冻结，确保离开上一格立即合并，且本格输入中途不跳焦
  const freshRuns = runsFor(row, displaySizes.value, mergeOn.value, extraSet.value)
  const actualRun = freshRuns.find((x) => x.from <= run.from && run.from <= x.to) ?? run
  frozenRowRuns.value = freshRuns
  focusedRowIdx.value = ri
  editingCellId.value = cellKey(row, actualRun)
  const s0 = actualRun.sizes[0]
  editingCellText.value = s0 != null && row.bad?.[s0] ? row.bad[s0]! : actualRun.value == null ? '' : String(actualRun.value)

  if (actualRun.from !== run.from || actualRun.to !== run.to) {
    const r0 = targetEl?.dataset.r0 != null ? Number(targetEl.dataset.r0) : null
    const c0 = targetEl?.dataset.c0 != null ? Number(targetEl.dataset.c0) : null
    if (r0 != null && c0 != null) {
      void nextTick(() => focusAt(r0, c0))
    }
  } else {
    targetEl?.select()
  }
}

function onCellInput(ri: number, run: SizeCellRun, event: Event) {
  const row = rows.value[ri]
  if (!row) return
  const raw = (event.target as HTMLInputElement).value
  editingCellText.value = raw
  const parsed = parseSizeValue(raw)
  for (const s of run.sizes) {
    if (parsed.empty) {
      delete row.values[s]
      if (row.bad) {
        delete row.bad[s]
        if (!Object.keys(row.bad).length) delete row.bad
      }
    } else if (parsed.bad != null) {
      delete row.values[s]
      row.bad = { ...(row.bad ?? {}), [s]: parsed.bad }
    } else if (parsed.value != null) {
      row.values[s] = parsed.value
      if (row.bad) {
        delete row.bad[s]
        if (!Object.keys(row.bad).length) delete row.bad
      }
    }
    if (row.filled?.includes(s)) {
      row.filled = row.filled.filter((x) => x !== s)
      if (!row.filled.length) delete row.filled
    }
  }
}

function onCellBlur(ri: number) {
  if (mouseDown) {
    pendingPruneIdx = ri
    return
  }
  pruneRow(ri)
  if (focusedRowIdx.value === ri) {
    focusedRowIdx.value = null
    frozenRowRuns.value = null
    editingCellId.value = null
    editingCellText.value = ''
  }
}

function onSplit(ri: number, run: SizeCellRun) {
  const row = rows.value[ri]
  if (!row) return
  row.splits = splitRun(row.splits, displaySizes.value, run.from, run.to)
  clearEditing()
  void nextTick(() => {
    if (isVertical.value) focusAt(run.from, ri)
    else focusAt(ri, run.from + 1)
  })
}

function onJoin(ri: number, run: SizeCellRun) {
  const row = rows.value[ri]
  const first = run.sizes[0]
  if (!row || !first) return
  row.splits = joinSplit(row.splits, first)
  clearEditing()
}

// ---------- 公差编辑 ----------
function tolDisplay(row: CraftDraftRow): string {
  const key = row._key ?? row.part
  if (editingTolKey.value === key) return editingTolText.value
  return fmtTol(row.tolPlus, row.tolMinus, row.tolBadText)
}

function onTolFocus(row: CraftDraftRow, event: FocusEvent) {
  const key = row._key ?? row.part
  editingTolKey.value = key
  editingTolText.value = fmtTol(row.tolPlus, row.tolMinus, row.tolBadText)
  ;(event.target as HTMLInputElement | null)?.select()
}

function onTolInput(row: CraftDraftRow, event: Event) {
  const raw = (event.target as HTMLInputElement).value
  editingTolText.value = raw
  const parsed = parseTol(raw)
  row.tolPlus = parsed.tolPlus
  row.tolMinus = parsed.tolMinus
  row.tolBadText = parsed.bad
}

function onTolBlur() {
  editingTolKey.value = null
  editingTolText.value = ''
}

// ---------- 键盘回车往下走（合并格跳到下面） ----------
function focusAt(r: number, c: number): boolean {
  const inputs = rootRef.value?.querySelectorAll<HTMLInputElement>('input[data-r0]')
  if (!inputs) return false
  for (const el of inputs) {
    const r0 = Number(el.dataset.r0)
    const r1 = Number(el.dataset.r1)
    const c0 = Number(el.dataset.c0)
    const c1 = Number(el.dataset.c1)
    if (r0 <= r && r <= r1 && c0 <= c && c <= c1) {
      el.focus()
      el.select()
      return true
    }
  }
  return false
}

async function onGridEnter(event: KeyboardEvent) {
  if (event.isComposing) return
  const el = event.target as HTMLElement | null
  if (!el || el.tagName !== 'INPUT' || el.dataset.r0 == null) return
  event.preventDefault()
  const r0 = Number(el.dataset.r0)
  const r1 = Number(el.dataset.r1)
  const c0 = Number(el.dataset.c0)
  if (focusedRowIdx.value != null) {
    pruneRow(focusedRowIdx.value)
    clearEditing()
  }
  await nextTick()
  focusAt(event.shiftKey ? r0 - 1 : r1 + 1, c0)
}

// ---------- 单元格状态标记 ----------
function cellIsBad(row: CraftDraftRow, run: SizeCellRun): boolean {
  return run.sizes.some((s) => !!row.bad?.[s])
}

function cellIsMissing(ri: number, run: SizeCellRun): boolean {
  if (props.disabled || run.sizes.length !== 1) return false
  return analysis.value.missingCells.has(`${ri}:${run.sizes[0]}`)
}

function cellIsDim(run: SizeCellRun): boolean {
  if (props.disabled) return false
  return run.sizes.every((s) => analysis.value.emptySizes.has(s) || extraSet.value.has(s))
}

function cellIsFilled(row: CraftDraftRow, run: SizeCellRun): boolean {
  return !!row.filled?.length && run.sizes.some((s) => row.filled!.includes(s))
}

function cellDiffInfo(row: CraftDraftRow, run: SizeCellRun): string | null {
  if (!row.diffPrev) return null
  const diffs = run.sizes
    .filter((s) => s in row.diffPrev! && row.values[s] !== row.diffPrev![s])
    .map((s) => ({ size: s, prev: row.diffPrev![s] }))
  if (!diffs.length) return null
  if (diffs.length === 1) return `导入前是 ${diffs[0]!.prev == null ? '空' : diffs[0]!.prev}`
  const uniq = new Set(diffs.map((d) => String(d.prev ?? '空')))
  if (uniq.size === 1) return `导入前是 ${diffs[0]!.prev == null ? '空' : diffs[0]!.prev}`
  return diffs.map((d) => `${d.size} 导入前是 ${d.prev == null ? '空' : d.prev}`).join('；')
}

function cellTooltip(row: CraftDraftRow, run: SizeCellRun): string | undefined {
  const parts: string[] = []
  const diff = cellDiffInfo(row, run)
  if (diff) parts.push(diff)
  if (cellIsFilled(row, run)) parts.push('沿用了上一码')
  if (cellIsBad(row, run)) parts.push('请填大于 0、小于 1000 的数（最多两位小数）或 "/"')
  return parts.length ? parts.join(' · ') : undefined
}

function removeRow(ri: number) {
  clearEditing()
  rows.value.splice(ri, 1)
}

// ---------- 加部位（能搜的下拉，挑了带方法和公差，也能写新的） ----------
const CREATE_PREFIX = '\u0000new:'
const partOptions = ref<SizePartOption[]>([])
const partQuery = ref('')
const partsLoading = ref(false)
let lastLoadedKeyword: string | null = null
let partSearchTimer: ReturnType<typeof setTimeout> | undefined
const partRequest = useLatestRequest()

async function loadSizeParts(keyword = '') {
  const read = partRequest.begin()
  partsLoading.value = true
  try {
    const list = await read.run(() => techPackApi.sizeParts(keyword || undefined))
    if (read.current()) {
      partOptions.value = list
      lastLoadedKeyword = keyword
    }
  } catch {
    // 取不到时仍可手工输入新部位
  } finally {
    if (read.current()) partsLoading.value = false
  }
}

function onPartSelectVisible(open: boolean) {
  if (open && lastLoadedKeyword !== '') void loadSizeParts('')
  if (!open) partQuery.value = ''
}

function onPartRemoteSearch(query: string) {
  partQuery.value = query
  clearTimeout(partSearchTimer)
  partSearchTimer = setTimeout(() => {
    void loadSizeParts(query.trim() || undefined)
  }, 180)
}

const filteredPartOptions = computed(() => {
  const q = partQuery.value.trim().toLowerCase()
  if (!q) return partOptions.value
  return partOptions.value.filter((o) => o.name.toLowerCase().includes(q))
})

const newPartCandidate = computed(() => {
  const text = partQuery.value.trim()
  if (!text || text.length > 32) return ''
  const norm = normPartName(text)
  return partOptions.value.some((o) => normPartName(o.name) === norm) ? '' : text
})

function addPartByPick(val: string | undefined) {
  if (!val) return
  clearEditing()
  let name: string
  let opt: SizePartOption | undefined
  if (val.startsWith(CREATE_PREFIX)) {
    name = val.slice(CREATE_PREFIX.length).trim()
  } else {
    opt = partOptions.value.find((o) => o.name === val)
    name = opt?.name ?? val.trim()
  }
  if (!name) return

  const norm = normPartName(name)
  const existIdx = rows.value.findIndex((r) => normPartName(r.part) === norm)
  if (existIdx >= 0) {
    ElMessage.warning(`「${name}」已经在尺寸表里了`)
    void nextTick(() => {
      if (isVertical.value) focusAt(-1, existIdx)
      else focusAt(existIdx, 0)
    })
    return
  }
  if (rows.value.length >= 60) {
    ElMessage.warning('尺寸表最多 60 个部位')
    return
  }

  rows.value.push({
    _key: nextKey(),
    part: name,
    tolPlus: opt?.tolPlus ?? null,
    tolMinus: opt?.tolMinus ?? null,
    method: opt?.method ?? null,
    values: {},
    splits: [],
  })
  partQuery.value = ''
  const ri = rows.value.length - 1
  void nextTick(() => {
    if (displaySizes.value.length) {
      if (isVertical.value) focusAt(0, ri)
      else focusAt(ri, 1)
    }
  })
}

// ---------- 空表时：照同品类上一款带部位 ----------
const suggest = ref<SizePartSuggest | null>(null)
let suggestedForPackId: string | null = null
const suggestRequest = useLatestRequest()

watch(
  [() => props.packId, () => props.disabled, () => rows.value.length === 0] as const,
  async ([packId, disabled, empty]) => {
    if (disabled || !empty || !packId) return
    if (suggestedForPackId === packId) return
    suggestedForPackId = packId
    suggest.value = null
    const read = suggestRequest.begin()
    try {
      const res = await read.run(() => techPackApi.sizePartsSuggest(packId))
      if (read.current()) suggest.value = res
    } catch {
      // 查不到就不出建议
    }
  },
  { immediate: true },
)

function applySuggest() {
  const s = suggest.value
  if (!s?.rows.length) return
  clearEditing()
  rows.value = s.rows.map((r) => ({
    _key: nextKey(),
    part: r.part,
    tolPlus: r.tolPlus,
    tolMinus: r.tolMinus,
    method: r.method ?? null,
    values: {},
    splits: [],
  }))
  ElMessage.success(`带了 ${s.styleCode} 的 ${s.rows.length} 个部位`)
}

// ---------- 生效前检查点击跳转高亮（2.4 秒） ----------
const flashSize = ref<string | null>(null)
const flashWhole = ref(false)
let flashTimer: ReturnType<typeof setTimeout> | undefined

async function focusSize(size: string | null) {
  clearTimeout(flashTimer)
  flashSize.value = size
  flashWhole.value = size === null
  flashTimer = setTimeout(() => {
    flashSize.value = null
    flashWhole.value = false
  }, 2400)
  await nextTick()
  if (size == null) {
    rootRef.value?.scrollIntoView({ behavior: 'smooth', block: 'center' })
    return
  }
  const target = rootRef.value?.querySelector<HTMLElement>(`[data-flash-size="${CSS.escape(size)}"]`)
  if (target) target.scrollIntoView({ behavior: 'smooth', block: 'center', inline: 'center' })
  else rootRef.value?.scrollIntoView({ behavior: 'smooth', block: 'center' })
}

defineExpose({ focusSize })

function sizeHeaderNote(s: string): string {
  if (extraSet.value.has(s)) return '不在尺码组里'
  if (!props.disabled && analysis.value.namedCount > 0 && analysis.value.emptySizes.has(s)) return '没填，导出不带'
  return ''
}

function isRunFlashed(run: SizeCellRun): boolean {
  return flashSize.value != null && run.sizes.includes(flashSize.value)
}

function onMergeToggle() {
  clearEditing()
}
</script>

<template>
  <section ref="rootRef" class="craft-chart" :class="{ 'is-flash-whole': flashWhole }">
    <div class="chart-bar">
      <div class="chart-title">
        <strong>尺寸表</strong>
        <span class="dim">单位 cm</span>
        <span v-if="sizeGroupName" class="dim">{{ sizeGroupName }}（{{ sizes.length }} 码）</span>
        <span v-if="baseSize" class="dim">基码 <strong class="ink">{{ baseSize }}</strong></span>
        <template v-if="analysis.namedCount > 0">
          <span class="dim num">{{ analysis.namedCount }} 个部位 · 导出 {{ analysis.exportSizes.length }} 个码</span>
          <span v-if="!disabled && emptyInGroup.length" class="dim empty-hint" :title="`${emptyInGroup.join('、')} 整列没填，导出时不出现`">
            （{{ emptyInGroup.length <= 4 ? emptyInGroup.join('、') : `${emptyInGroup.slice(0, 3).join('、')} 等 ${emptyInGroup.length} 码` }}整列没填）
          </span>
          <span v-if="!disabled && analysis.missingCount > 0" class="warn-txt num">{{ analysis.missingCount }} 格没填</span>
        </template>
      </div>

      <div class="chart-acts">
        <el-checkbox v-model="mergeOn" size="small" @change="onMergeToggle">一样的数合成一格</el-checkbox>
        <el-segmented :model-value="orientState.orient" size="small" :options="ORIENT_OPTIONS" @change="onOrientChange" />
        <el-select
          v-if="!disabled"
          :model-value="''"
          size="small"
          filterable
          remote
          default-first-option
          :remote-method="onPartRemoteSearch"
          :loading="partsLoading"
          placeholder="加部位"
          no-match-text="输入名字直接加"
          no-data-text="输入部位名按回车添加"
          class="add-part-select"
          @visible-change="onPartSelectVisible"
          @change="addPartByPick"
        >
          <el-option v-for="o in filteredPartOptions" :key="o.name" :label="o.name" :value="o.name">
            <div class="part-opt">
              <span>{{ o.name }}</span>
              <span class="dim small">
                {{ [fmtTol(o.tolPlus, o.tolMinus), o.method].filter(Boolean).join(' · ') }}
                <template v-if="o.styleCount"> · {{ o.styleCount }}款</template>
              </span>
            </div>
          </el-option>
          <el-option v-if="newPartCandidate" :key="CREATE_PREFIX" :label="newPartCandidate" :value="CREATE_PREFIX + newPartCandidate" class="create-opt">
            ＋ 新增部位「{{ newPartCandidate }}」
          </el-option>
        </el-select>
      </div>
    </div>

    <p v-if="!disabled && hasBadTol" class="tol-warn">有公差读不出来，标红的格子改成 1、±1 或 +1/-0.5 这样</p>

    <!-- 空表 -->
    <div v-if="!rows.length" class="chart-empty">
      <template v-if="!disabled">
        <p class="dim">
          <template v-if="suggest && suggest.rows.length">
            还没有尺寸表：把工艺单 Excel 拖进来、点「加部位」，或者
            <button type="button" class="link-btn" @click="applySuggest">
              照同品类上一款带部位：{{ suggest.styleCode }}（{{ suggest.categoryName }}，{{ suggest.rows.length }} 个部位）
            </button>
          </template>
          <template v-else>还没有尺寸表：把工艺单 Excel 拖进来，或者点加部位</template>
        </p>
      </template>
      <p v-else class="dim">这一版没有尺寸表</p>
    </div>

    <!-- 只读但整表所有码都没填数 -->
    <div v-else-if="disabled && !displaySizes.length" class="chart-empty">
      <p class="dim">尺寸表有 {{ analysis.namedCount }} 个部位，但各尺码都还没填数，导出时不出尺寸表</p>
    </div>

    <!-- 表格主体 -->
    <div v-else class="chart-scroll" @keydown.enter="onGridEnter">
      <!-- 横排：一行一个部位，一列一个尺码 -->
      <table v-if="!isVertical" class="chart-grid" :class="{ readonly: disabled }">
        <thead>
          <tr>
            <th class="sticky-col col-part">部位</th>
            <th
              v-for="s in displaySizes"
              :key="s"
              :data-flash-size="s"
              class="col-size num"
              :class="{
                'is-base': s === baseSize && !extraSet.has(s),
                'is-empty': !disabled && !extraSet.has(s) && analysis.namedCount > 0 && analysis.emptySizes.has(s),
                'is-out': extraSet.has(s),
                'is-flash': flashSize === s,
              }"
            >
              <span>{{ s }}</span>
              <small v-if="s === baseSize && !extraSet.has(s)" class="base-tag">基码</small>
              <em v-if="sizeHeaderNote(s)" class="hdr-note">{{ sizeHeaderNote(s) }}</em>
            </th>
            <th class="col-tol">公差</th>
            <th class="col-method">测量方法</th>
            <th v-if="!disabled" class="col-op" />
          </tr>
        </thead>
        <tbody>
          <tr v-for="(row, ri) in rows" :key="row._key ?? ri">
            <td class="sticky-col col-part">
              <input
                v-if="!disabled"
                v-model="row.part"
                class="cell-inp inp-part"
                maxlength="32"
                placeholder="部位"
                :data-r0="ri"
                :data-r1="ri"
                :data-c0="0"
                :data-c1="0"
              />
              <span v-else class="ro-part">{{ row.part }}</span>
            </td>

            <td
              v-for="run in rowRuns[ri]"
              :key="`${run.from}-${run.to}`"
              :colspan="run.to - run.from + 1"
              class="col-size num"
              :class="{
                'is-merged': run.to > run.from,
                'is-miss': cellIsMissing(ri, run),
                'is-bad': cellIsBad(row, run),
                'is-dim': cellIsDim(run),
                'is-filled': cellIsFilled(row, run),
                'is-diff': !!cellDiffInfo(row, run),
                'is-flash': isRunFlashed(run),
              }"
              :title="cellTooltip(row, run)"
            >
              <template v-if="!disabled">
                <span v-if="run.to > run.from || run.canJoin" class="cell-acts">
                  <button
                    v-if="run.to > run.from"
                    type="button"
                    class="cell-act"
                    title="拆开以后单独改其中一个码"
                    @mousedown.prevent
                    @click="onSplit(ri, run)"
                  >拆开</button>
                  <button
                    v-if="run.canJoin"
                    type="button"
                    class="cell-act"
                    title="和左边的数一样，合成一格"
                    @mousedown.prevent
                    @click="onJoin(ri, run)"
                  >合并</button>
                </span>
                <input
                  class="cell-inp inp-num"
                  :value="cellDisplayText(row, run)"
                  :data-r0="ri"
                  :data-r1="ri"
                  :data-c0="run.from + 1"
                  :data-c1="run.to + 1"
                  @focus="onCellFocus(ri, run, $event)"
                  @input="onCellInput(ri, run, $event)"
                  @blur="onCellBlur(ri)"
                />
              </template>
              <span v-else class="ro-val">{{ run.value == null ? '' : run.value }}</span>
            </td>

            <td class="col-tol num" :class="{ 'is-bad': !!row.tolBadText }">
              <input
                v-if="!disabled"
                class="cell-inp inp-tol"
                :value="tolDisplay(row)"
                placeholder="±1"
                :data-r0="ri"
                :data-r1="ri"
                :data-c0="displaySizes.length + 1"
                :data-c1="displaySizes.length + 1"
                @focus="onTolFocus(row, $event)"
                @input="onTolInput(row, $event)"
                @blur="onTolBlur"
              />
              <span v-else class="ro-val">{{ fmtTol(row.tolPlus, row.tolMinus, row.tolBadText) }}</span>
            </td>

            <td class="col-method">
              <input
                v-if="!disabled"
                v-model="row.method"
                class="cell-inp inp-method"
                maxlength="100"
                :title="row.method || ''"
                placeholder="测量方法"
                :data-r0="ri"
                :data-r1="ri"
                :data-c0="displaySizes.length + 2"
                :data-c1="displaySizes.length + 2"
              />
              <span v-else class="ro-method" :title="row.method || ''">{{ row.method || '' }}</span>
            </td>

            <td v-if="!disabled" class="col-op">
              <el-button link type="danger" size="small" @click="removeRow(ri)">删除</el-button>
            </td>
          </tr>
        </tbody>
      </table>

      <!-- 竖排：一行一个尺码，一列一个部位，最后两行是公差和测量方法 -->
      <table v-else class="chart-grid vertical" :class="{ readonly: disabled }">
        <thead>
          <tr>
            <th class="sticky-col col-size-v">尺码</th>
            <th v-for="(row, ri) in rows" :key="row._key ?? ri" class="col-part-v">
              <template v-if="!disabled">
                <div class="v-part-head">
                  <input
                    v-model="row.part"
                    class="cell-inp inp-part-v"
                    maxlength="32"
                    placeholder="部位"
                    :data-r0="-1"
                    :data-r1="-1"
                    :data-c0="ri"
                    :data-c1="ri"
                  />
                  <button type="button" class="v-del" title="删除这个部位" aria-label="删除" @click="removeRow(ri)">删除</button>
                </div>
              </template>
              <span v-else>{{ row.part }}</span>
            </th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="(s, si) in displaySizes"
            :key="s"
            :data-flash-size="s"
            :class="{ 'is-flash-row': flashSize === s }"
          >
            <th
              class="sticky-col col-size-v num"
              :class="{
                'is-base': s === baseSize && !extraSet.has(s),
                'is-empty': !disabled && !extraSet.has(s) && analysis.namedCount > 0 && analysis.emptySizes.has(s),
                'is-out': extraSet.has(s),
                'is-flash': flashSize === s,
              }"
            >
              <span>{{ s }}</span>
              <small v-if="s === baseSize && !extraSet.has(s)" class="base-tag">基码</small>
              <em v-if="sizeHeaderNote(s)" class="hdr-note">{{ sizeHeaderNote(s) }}</em>
            </th>

            <template v-for="(row, ri) in rows" :key="row._key ?? ri">
              <td
                v-if="verticalRunStart[ri]?.get(si)"
                :rowspan="verticalRunStart[ri]!.get(si)!.to - verticalRunStart[ri]!.get(si)!.from + 1"
                class="col-part-v num"
                :class="{
                  'is-merged': verticalRunStart[ri]!.get(si)!.to > verticalRunStart[ri]!.get(si)!.from,
                  'is-miss': cellIsMissing(ri, verticalRunStart[ri]!.get(si)!),
                  'is-bad': cellIsBad(row, verticalRunStart[ri]!.get(si)!),
                  'is-dim': cellIsDim(verticalRunStart[ri]!.get(si)!),
                  'is-filled': cellIsFilled(row, verticalRunStart[ri]!.get(si)!),
                  'is-diff': !!cellDiffInfo(row, verticalRunStart[ri]!.get(si)!),
                  'is-flash': isRunFlashed(verticalRunStart[ri]!.get(si)!),
                }"
                :title="cellTooltip(row, verticalRunStart[ri]!.get(si)!)"
              >
                <template v-if="!disabled">
                  <span v-if="verticalRunStart[ri]!.get(si)!.to > verticalRunStart[ri]!.get(si)!.from || verticalRunStart[ri]!.get(si)!.canJoin" class="cell-acts">
                    <button
                      v-if="verticalRunStart[ri]!.get(si)!.to > verticalRunStart[ri]!.get(si)!.from"
                      type="button"
                      class="cell-act"
                      title="拆开以后单独改其中一个码"
                      @mousedown.prevent
                      @click="onSplit(ri, verticalRunStart[ri]!.get(si)!)"
                    >拆开</button>
                    <button
                      v-if="verticalRunStart[ri]!.get(si)!.canJoin"
                      type="button"
                      class="cell-act"
                      title="和上面的数一样，合成一格"
                      @mousedown.prevent
                      @click="onJoin(ri, verticalRunStart[ri]!.get(si)!)"
                    >合并</button>
                  </span>
                  <input
                    class="cell-inp inp-num"
                    :value="cellDisplayText(row, verticalRunStart[ri]!.get(si)!)"
                    :data-r0="verticalRunStart[ri]!.get(si)!.from"
                    :data-r1="verticalRunStart[ri]!.get(si)!.to"
                    :data-c0="ri"
                    :data-c1="ri"
                    @focus="onCellFocus(ri, verticalRunStart[ri]!.get(si)!, $event)"
                    @input="onCellInput(ri, verticalRunStart[ri]!.get(si)!, $event)"
                    @blur="onCellBlur(ri)"
                  />
                </template>
                <span v-else class="ro-val">{{ verticalRunStart[ri]!.get(si)!.value == null ? '' : verticalRunStart[ri]!.get(si)!.value }}</span>
              </td>
            </template>
          </tr>

          <tr class="meta-row">
            <th class="sticky-col col-size-v">公差</th>
            <td v-for="(row, ri) in rows" :key="row._key ?? ri" class="col-part-v num" :class="{ 'is-bad': !!row.tolBadText }">
              <input
                v-if="!disabled"
                class="cell-inp inp-tol"
                :value="tolDisplay(row)"
                placeholder="±1"
                :data-r0="displaySizes.length"
                :data-r1="displaySizes.length"
                :data-c0="ri"
                :data-c1="ri"
                @focus="onTolFocus(row, $event)"
                @input="onTolInput(row, $event)"
                @blur="onTolBlur"
              />
              <span v-else class="ro-val">{{ fmtTol(row.tolPlus, row.tolMinus, row.tolBadText) }}</span>
            </td>
          </tr>

          <tr class="meta-row">
            <th class="sticky-col col-size-v">测量方法</th>
            <td v-for="(row, ri) in rows" :key="row._key ?? ri" class="col-part-v">
              <input
                v-if="!disabled"
                v-model="row.method"
                class="cell-inp inp-method-v"
                maxlength="100"
                :title="row.method || ''"
                placeholder="测量方法"
                :data-r0="displaySizes.length + 1"
                :data-r1="displaySizes.length + 1"
                :data-c0="ri"
                :data-c1="ri"
              />
              <span v-else class="ro-method" :title="row.method || ''">{{ row.method || '' }}</span>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>

<style scoped>
.craft-chart {
  padding: 12px 14px;
  background: var(--lm-paper);
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius);
  transition: box-shadow 0.3s, background 0.3s;
}

.craft-chart.is-flash-whole {
  background: var(--lm-pending-bg);
  box-shadow: 0 0 0 2px var(--lm-pending-line);
}

.chart-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
  margin-bottom: 10px;
}

.chart-title {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px 10px;
  font-size: 13px;
}

.chart-title .ink {
  color: var(--lm-ink);
}

.chart-acts {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 10px;
}

.add-part-select {
  width: 156px;
}

.part-opt {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
}

.create-opt {
  color: var(--lm-accent);
}

.warn-txt {
  font-weight: 500;
  color: var(--lm-pending-text);
}

.empty-hint {
  font-size: 12px;
}

.tol-warn {
  margin: 0 0 8px;
  font-size: 12.5px;
  color: var(--lm-danger-text);
}

.chart-empty {
  padding: 18px 14px;
  font-size: 13px;
  text-align: center;
  border: 1px dashed var(--lm-line);
  border-radius: var(--lm-radius-sm);
}

.link-btn {
  padding: 0;
  font: inherit;
  color: var(--lm-accent);
  cursor: pointer;
  background: none;
  border: 0;
}

.link-btn:hover {
  text-decoration: underline;
}

.chart-scroll {
  overflow-x: auto;
}

/* separate + 只画右、下两条边线：第一列 sticky 横滚时边线跟着走 */
.chart-grid {
  width: max-content;
  min-width: 100%;
  font-size: 12.5px;
  border-collapse: separate;
  border-spacing: 0;
  border-top: 1px solid var(--lm-line);
  border-left: 1px solid var(--lm-line);
}

.chart-grid th,
.chart-grid td {
  position: relative;
  height: 32px;
  padding: 0;
  vertical-align: middle;
  background: var(--lm-paper);
  border-right: 1px solid var(--lm-line);
  border-bottom: 1px solid var(--lm-line);
}

.chart-grid th {
  padding: 4px 8px;
  font-weight: 500;
  color: var(--lm-ink-2);
  text-align: center;
  white-space: nowrap;
  background: var(--lm-subtle);
}

.chart-grid .sticky-col {
  position: sticky;
  left: 0;
  z-index: 2;
  box-shadow: 2px 0 4px color-mix(in srgb, var(--lm-ink) 5%, transparent);
}

.chart-grid thead .sticky-col {
  z-index: 3;
}

.col-part {
  min-width: 112px;
  text-align: left;
}

.col-size {
  min-width: 68px;
  text-align: center;
}

.col-size-v {
  min-width: 96px;
  text-align: left;
}

.col-part-v {
  min-width: 96px;
  text-align: center;
}

.col-tol {
  min-width: 82px;
  text-align: center;
}

.col-method {
  min-width: 170px;
  text-align: left;
}

.col-op {
  width: 56px;
  padding: 0 6px;
  text-align: center;
  white-space: nowrap;
}

.base-tag {
  display: block;
  font-size: 10.5px;
  font-weight: 500;
  line-height: 1.2;
  color: var(--lm-accent-2);
}

.hdr-note {
  display: block;
  font-size: 10.5px;
  font-style: normal;
  font-weight: 400;
  line-height: 1.2;
  color: var(--lm-muted);
}

.chart-grid th.is-base {
  background: var(--lm-accent-bg);
}

.chart-grid th.is-empty {
  color: var(--lm-muted);
  background: var(--lm-greige-2);
}

.chart-grid th.is-out {
  color: var(--lm-danger-text);
  background: var(--lm-danger-bg);
}

.chart-grid th.is-out .hdr-note {
  color: var(--lm-danger-text);
}

.cell-inp {
  display: block;
  width: 100%;
  height: 100%;
  min-height: 31px;
  padding: 4px 6px;
  font: inherit;
  color: inherit;
  background: transparent;
  border: 0;
  outline: none;
}

.cell-inp:focus {
  background: var(--lm-paper);
  box-shadow: inset 0 0 0 2px var(--lm-accent);
}

.inp-part {
  font-weight: 500;
  color: var(--lm-ink);
}

.inp-part-v {
  font-weight: 500;
  color: var(--lm-ink);
  text-align: center;
}

.inp-num,
.inp-tol {
  text-align: center;
}

.inp-method,
.inp-method-v {
  text-align: left;
}

.inp-method-v {
  font-size: 12px;
}

/* 竖排部位表头：输入框 + 删除 */
.v-part-head {
  display: flex;
  flex-direction: column;
  align-items: stretch;
}

.v-del {
  padding: 1px 4px;
  font-size: 11px;
  color: var(--lm-danger-text);
  cursor: pointer;
  background: none;
  border: 0;
  opacity: 0;
  transition: opacity 0.12s;
}

.col-part-v:hover .v-del,
.col-part-v:focus-within .v-del {
  opacity: 1;
}

@media (hover: none) {
  .v-del {
    opacity: 1;
  }
}

.v-del:hover {
  text-decoration: underline;
}

/* 合并单元格：输入框铺满整个合并区，悬停/聚焦出拆开/合并小按钮 */
.chart-grid td.is-merged {
  background: var(--lm-paper);
}

.chart-grid.vertical td.is-merged .cell-inp {
  position: absolute;
  inset: 0;
  height: 100%;
}

.cell-acts {
  position: absolute;
  top: 2px;
  right: 2px;
  z-index: 2;
  display: none;
  gap: 2px;
}

.chart-grid td:hover .cell-acts,
.chart-grid td:focus-within .cell-acts {
  display: inline-flex;
}

.cell-act {
  padding: 0 5px;
  font-size: 11px;
  line-height: 1.45;
  color: var(--lm-accent-2);
  cursor: pointer;
  background: var(--lm-paper);
  border: 1px solid var(--lm-accent-line);
  border-radius: 3px;
}

.cell-act:hover {
  background: var(--lm-accent-bg);
}

/* 单元格状态色（均取 tokens.css，对比度 >= 4.5:1） */
.chart-grid td.is-dim {
  background: var(--lm-greige-2);
}

.chart-grid td.is-filled {
  color: var(--lm-ink-2);
  background: var(--lm-greige);
}

.chart-grid td.is-diff {
  color: var(--lm-accent-2);
  background: var(--lm-accent-bg);
  box-shadow: inset 0 0 0 1px var(--lm-accent-line);
}

.chart-grid td.is-miss {
  background: var(--lm-pending-bg);
  box-shadow: inset 0 0 0 1px var(--lm-pending-line);
}

.chart-grid td.is-bad {
  color: var(--lm-danger-text);
  background: var(--lm-danger-bg);
  box-shadow: inset 0 0 0 1px var(--lm-danger-line);
}

.chart-grid th.is-flash,
.chart-grid td.is-flash,
.chart-grid tr.is-flash-row > th,
.chart-grid tr.is-flash-row > td {
  background: var(--lm-pending-bg) !important;
  box-shadow: inset 0 0 0 1.5px var(--lm-pending-text);
  transition: background 0.3s;
}

.meta-row th {
  color: var(--lm-muted);
  background: var(--lm-subtle);
}

.ro-part {
  display: block;
  padding: 5px 10px;
  font-weight: 500;
  color: var(--lm-ink);
  white-space: nowrap;
}

.ro-val {
  display: block;
  padding: 5px 8px;
  white-space: nowrap;
}

.ro-method {
  display: block;
  max-width: 240px;
  padding: 5px 8px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.small {
  font-size: 11.5px;
}
</style>
