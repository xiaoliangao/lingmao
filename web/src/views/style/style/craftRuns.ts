import type {
  CraftContent,
  CraftForm,
  CraftImport,
  CraftSection,
  CraftText,
  SizeChartRow,
} from '@/types/techpack'

/**
 * 工艺单尺寸表的合并段、拆开/合并、漏填统计、只读过滤、导入应用与保存校验（docs/api/01-资料包.md §4.3，RFC 033 §3.2、§3.5）。
 * 保持纯 TypeScript、不依赖 Vue / Element Plus，node --test 直接运行。
 */

/** 草稿里的一行尺寸表：比 SizeChartRow 多页面编辑/导入用的临时标记，保存前全部去掉 */
export interface CraftDraftRow extends SizeChartRow {
  /** 客户端稳定 key，不发后端 */
  _key?: string
  /** 读不出来的格子：尺码 → 原样的字（标红、保存前拦截） */
  bad?: Record<string, string>
  /** 公差读不出来时的原样字（标红、保存前拦截） */
  tolBadText?: string | null
  /** 号型同身高、空着，沿用了上一码的码（浅色标） */
  filled?: string[]
  /** 和导入前不一样的格子：尺码 → 导入前原来的值（褐色标，悬停看原来的数） */
  diffPrev?: Record<string, number | '/' | null>
}

export interface CraftDraft {
  sizeChart: CraftDraftRow[]
  texts: CraftText[]
  packingMode: string | null
  /** 导入带来的、不在款式尺码组里的码（标红"不在尺码组里"，保存时不存） */
  extraSizes: string[]
}

export interface SizeCellRun {
  /** 起始尺码下标（在传入的 sizes 数组里） */
  from: number
  /** 结束尺码下标（含） */
  to: number
  /** 覆盖的尺码列表 */
  sizes: string[]
  /** 格子的值（number | '/' | null；null 表示空或读不出来） */
  value: number | '/' | null
  /** 拆开过、和前一个码数仍然一样（mergeOn 开启时出"合并"按钮） */
  canJoin: boolean
}

export interface SizeChartAnalysis {
  namedCount: number
  exportSizes: string[]
  emptySizes: Set<string>
  partialSizes: Set<string>
  /** `${rowIndex}:${size}`：一个码填了一部分时的空格 */
  missingCells: Set<string>
  missingCount: number
}

export type PrepareCraftResult =
  | { ok: true; form: CraftForm }
  | { ok: false; errors: string[] }

const SECTION_LABELS: Record<CraftSection, string> = {
  CUT: '裁剪要求',
  SEW: '缝制要求',
  DETAIL: '部位工艺细则',
  QUALITY: '做工品质',
  BUTTON: '锁钉要求',
  PRESS: '整烫说明',
  LABEL: '缝制唛',
  LABEL_POS: '洗唛位置',
  HEAT_LABEL: '烫标',
  PACK_NOTE: '包装说明',
  NOTE: '注意',
}

const SECTION_LIST: { section: CraftSection; own?: boolean }[] = [
  { section: 'CUT' },
  { section: 'SEW' },
  { section: 'DETAIL', own: true },
  { section: 'QUALITY' },
  { section: 'BUTTON' },
  { section: 'PRESS' },
  { section: 'LABEL' },
  { section: 'LABEL_POS', own: true },
  { section: 'HEAT_LABEL' },
  { section: 'PACK_NOTE', own: true },
  { section: 'NOTE' },
]

/** 部位名规整后用于查重、比对（去首尾空白、全角半角统一、不分大小写） */
export function normPartName(name: string): string {
  return name.trim().normalize('NFKC').toLowerCase()
}

/**
 * 计算一个部位顺着尺码方向的合并段：
 * - 挨着的码数一样（含 `'/'`）合成一格；空值、读不出来的格子不合并
 * - `splits` 里记着"这个码前面断开"，断开处不合
 * - `mergeOn = false` 时一格一个码
 * - `extraSizes`（不在尺码组里的码）不和尺码组里的码跨界合并
 * - 只算当前这一行，天然不跨部位
 */
export function runsFor(
  row: Pick<SizeChartRow, 'values' | 'splits'>,
  sizes: readonly string[],
  mergeOn: boolean,
  extraSizes?: ReadonlySet<string>,
): SizeCellRun[] {
  const splitSet = new Set(row.splits ?? [])
  const vals = sizes.map((s) => {
    const v = row.values[s]
    return v != null ? v : null
  })
  const out: SizeCellRun[] = []
  for (let i = 0; i < vals.length;) {
    let j = i
    const v0 = vals[i]!
    const out0 = extraSizes ? extraSizes.has(sizes[i]!) : false
    while (
      mergeOn
      && j + 1 < vals.length
      && v0 != null
      && vals[j + 1] === v0
      && !splitSet.has(sizes[j + 1]!)
      && (!extraSizes || extraSizes.has(sizes[j + 1]!) === out0)
    ) {
      j++
    }
    const firstSize = sizes[i]!
    const prevVal = i > 0 ? vals[i - 1]! : null
    const sameGroupAsPrev = i > 0 && (!extraSizes || extraSizes.has(sizes[i - 1]!) === out0)
    const canJoin = mergeOn && i > 0 && sameGroupAsPrev && splitSet.has(firstSize) && v0 != null && prevVal === v0
    out.push({
      from: i,
      to: j,
      sizes: sizes.slice(i, j + 1),
      value: v0,
      canJoin,
    })
    i = j + 1
  }
  return out
}

/** 拆开合并段 [from, to]：把 from+1 .. to 的尺码加进 splits（去重） */
export function splitRun(splits: readonly string[], sizes: readonly string[], from: number, to: number): string[] {
  const set = new Set(splits)
  for (let k = from + 1; k <= to; k++) {
    const s = sizes[k]
    if (s != null) set.add(s)
  }
  return [...set]
}

/** 合并拆开过的格：把 size 从 splits 里去掉 */
export function joinSplit(splits: readonly string[], size: string): string[] {
  return splits.filter((s) => s !== size)
}

/**
 * 离开一格重新合时清理失效的 split：
 * 只有该码有值且和尺码顺序里的上一个码值相同时，split 才有意义；
 * 值改得不一样了或清空了就清掉，以后再改回一样时能自动合上（RFC 033 §3.5）
 */
export function pruneSplits(row: Pick<SizeChartRow, 'values' | 'splits'>, sizes: readonly string[]): string[] {
  if (!row.splits?.length) return []
  const idxOf = new Map(sizes.map((s, i) => [s, i]))
  return row.splits.filter((s) => {
    const idx = idxOf.get(s)
    if (idx == null || idx <= 0) return false
    const cur = row.values[s]
    const prev = row.values[sizes[idx - 1]!]
    return cur != null && prev === cur
  })
}

/**
 * 统计尺寸表每个码的填写情况（只算款式尺码组 groupSizes 和有部位名的行）：
 * - 整列空着：emptySizes（不标黄、导出不带）
 * - 填了一部分：partialSizes，其中没填且不是读不出来的格子计入 missingCells（"N 格没填"，标黄）
 * - '/' 算填了
 */
export function analyzeSizeChart(rows: readonly CraftDraftRow[], groupSizes: readonly string[]): SizeChartAnalysis {
  const namedIndices: number[] = []
  rows.forEach((r, i) => {
    if (r.part.trim()) namedIndices.push(i)
  })
  const namedCount = namedIndices.length
  const emptySizes = new Set<string>()
  const partialSizes = new Set<string>()
  const exportSizes: string[] = []
  const missingCells = new Set<string>()

  for (const s of groupSizes) {
    let filled = 0
    for (const ri of namedIndices) {
      if (rows[ri]!.values[s] != null) filled++
    }
    if (namedCount === 0 || filled === 0) {
      emptySizes.add(s)
    } else {
      exportSizes.push(s)
      if (filled < namedCount) {
        partialSizes.add(s)
        for (const ri of namedIndices) {
          const row = rows[ri]!
          if (row.values[s] == null && !row.bad?.[s]) {
            missingCells.add(`${ri}:${s}`)
          }
        }
      }
    }
  }

  return {
    namedCount,
    exportSizes,
    emptySizes,
    partialSizes,
    missingCells,
    missingCount: missingCells.size,
  }
}

/** 只读时去掉整列空着的码（'/' 算有值，保留） */
export function visibleReadonlySizes(
  rows: readonly Pick<SizeChartRow, 'part' | 'values'>[],
  sizes: readonly string[],
): string[] {
  return sizes.filter((s) => rows.some((r) => r.part.trim() !== '' && r.values[s] != null))
}

/** 从详情的 CraftContent 构造页面草稿（缺段时补全 11 段） */
export function hydrateCraftDraft(craft: CraftContent | null | undefined, keyGen: () => string): CraftDraft {
  const sizeChart: CraftDraftRow[] = (craft?.sizeChart ?? []).map((r) => ({
    part: r.part,
    tolPlus: r.tolPlus,
    tolMinus: r.tolMinus,
    method: r.method,
    values: { ...(r.values ?? {}) },
    splits: [...(r.splits ?? [])],
    _key: keyGen(),
  }))
  const bySection = new Map((craft?.texts ?? []).map((t) => [t.section, t]))
  const texts: CraftText[] = SECTION_LIST.map((sec) => {
    const hit = bySection.get(sec.section)
    return hit
      ? { section: sec.section, content: hit.content ?? '', standard: sec.own ? false : hit.standard }
      : { section: sec.section, content: '', standard: !sec.own }
  })
  return {
    sizeChart,
    texts,
    packingMode: craft?.packingMode ?? null,
    extraSizes: [],
  }
}

/**
 * 把后端 craftImport 的识别结果填进草稿（01 §4.3）：
 * - table != null 时整张替换 sizeChart；和 baseline 里原来有数的格子不一样时记 diffPrev（标褐色、悬停看原来的数）
 * - table == null（没认出尺寸表）时保留原 sizeChart 不清空
 * - 工艺说明只更新认出来的段落（standard = true 记用标准，其余记本款改过/本款填）；没认出来的段落不动
 * - 包装方式认出来了才换
 */
export function applyImportToDraft(
  baseline: CraftDraft,
  imp: CraftImport,
  keyGen: () => string,
): CraftDraft {
  const prevByPart = new Map<string, CraftDraftRow>()
  for (const r of baseline.sizeChart) {
    const k = normPartName(r.part)
    if (k && !prevByPart.has(k)) prevByPart.set(k, r)
  }

  let nextSizeChart: CraftDraftRow[]
  let nextExtraSizes: string[]
  if (imp.table != null) {
    nextExtraSizes = [...(imp.sizeGroup.extra ?? [])]
    nextSizeChart = imp.sizeChart.map((r) => {
      const values: Record<string, number | '/'> = { ...(r.values ?? {}) }
      const bad: Record<string, string> = { ...(r.bad ?? {}) }
      const filled = [...(r.filled ?? [])]
      const oldRow = prevByPart.get(normPartName(r.part))
      const diffPrev: Record<string, number | '/' | null> = {}
      if (oldRow) {
        const allSizes = new Set([...Object.keys(oldRow.values), ...Object.keys(values)])
        for (const s of allSizes) {
          const oldVal = oldRow.values[s]
          const newVal = values[s]
          // 草稿里原来就有数的格子，和原来不一样的标褐色，悬停看原来的数
          if (oldVal != null && newVal !== oldVal) {
            diffPrev[s] = oldVal
          }
        }
      }
      const row: CraftDraftRow = {
        _key: keyGen(),
        part: r.part,
        tolPlus: r.tolBad ? null : r.tolPlus,
        tolMinus: r.tolBad ? null : r.tolMinus,
        method: r.method ?? null,
        values,
        splits: [...(r.splits ?? [])],
      }
      if (Object.keys(bad).length) row.bad = bad
      if (r.tolBad && r.tolText) row.tolBadText = r.tolText
      if (filled.length) row.filled = filled
      if (Object.keys(diffPrev).length) row.diffPrev = diffPrev
      return row
    })
  } else {
    nextSizeChart = baseline.sizeChart.map((r) => ({
      ...r,
      values: { ...r.values },
      splits: [...r.splits],
      ...(r.bad ? { bad: { ...r.bad } } : {}),
      ...(r.filled ? { filled: [...r.filled] } : {}),
      ...(r.diffPrev ? { diffPrev: { ...r.diffPrev } } : {}),
    }))
    nextExtraSizes = [...baseline.extraSizes]
  }

  const impTexts = new Map((imp.texts ?? []).map((t) => [t.section, t]))
  const ownSet = new Set(SECTION_LIST.filter((s) => s.own).map((s) => s.section))
  const nextTexts: CraftText[] = baseline.texts.map((t) => {
    const hit = impTexts.get(t.section)
    if (!hit) return { ...t }
    return {
      section: t.section,
      content: hit.content,
      standard: ownSet.has(t.section) ? false : hit.standard,
    }
  })

  return {
    sizeChart: nextSizeChart,
    texts: nextTexts,
    packingMode: imp.packingMode != null ? imp.packingMode : baseline.packingMode,
    extraSizes: nextExtraSizes,
  }
}

function isCompletelyEmptyRow(r: CraftDraftRow): boolean {
  return (
    !r.part.trim()
    && r.tolPlus == null
    && r.tolMinus == null
    && !r.tolBadText
    && !(r.method && r.method.trim())
    && Object.keys(r.values).length === 0
    && (!r.bad || Object.keys(r.bad).length === 0)
  )
}

/**
 * 保存前校验并组装干净的 CraftForm（01 §3.17.1）：
 * - 拦住读不出来的格子（尺码组内的码）和读不出来的公差，列出具体位置
 * - 拦住有内容但没写部位名、部位重复、超 60 行、部位超 32 字、方法超 100 字、工艺说明超 4000 字
 * - 去掉页面上的读取标记、不在尺码组里的码、纯空行；texts 只发非标准且有字的段
 */
export function prepareCraftForm(craft: CraftDraft, groupSizes: readonly string[]): PrepareCraftResult {
  const sizeSet = new Set(groupSizes)
  const errors: string[] = []
  const badCells: string[] = []
  const keptRows: SizeChartRow[] = []
  const seenParts = new Set<string>()

  craft.sizeChart.forEach((row, idx) => {
    if (isCompletelyEmptyRow(row)) return
    const part = row.part.trim()
    const rowLabel = part || `第 ${idx + 1} 行`

    if (!part) {
      errors.push(`尺寸表第 ${idx + 1} 行还没填部位名`)
    } else {
      if (part.length > 32) errors.push(`部位「${part}」超过 32 个字`)
      const norm = normPartName(part)
      if (seenParts.has(norm)) errors.push(`部位「${part}」重复了`)
      seenParts.add(norm)
    }

    if (row.tolBadText) {
      badCells.push(`${rowLabel} 公差「${row.tolBadText}」`)
    }
    if (row.bad) {
      for (const s of groupSizes) {
        if (row.bad[s]) badCells.push(`${rowLabel} ${s}「${row.bad[s]}」`)
      }
    }

    const method = row.method?.trim() || null
    if (method && method.length > 100) {
      errors.push(`「${rowLabel}」的测量方法超过 100 个字`)
    }

    const values: Record<string, number | '/'> = {}
    for (const s of groupSizes) {
      const v = row.values[s]
      if (v != null) values[s] = v
    }
    const splits = pruneSplits({ values, splits: (row.splits ?? []).filter((s) => sizeSet.has(s) && values[s] != null) }, groupSizes)

    keptRows.push({
      part,
      tolPlus: row.tolPlus,
      tolMinus: row.tolMinus,
      method,
      values,
      splits,
    })
  })

  if (badCells.length) {
    const shown = badCells.slice(0, 6).join('、')
    const suffix = badCells.length > 6 ? ` 等 ${badCells.length} 格` : ''
    errors.unshift(`尺寸表有读不出来的格子，改好再保存：${shown}${suffix}`)
  }

  if (keptRows.length > 60) {
    errors.push(`尺寸表最多 60 个部位（现在有 ${keptRows.length} 个）`)
  }

  const texts: { section: CraftSection; content: string }[] = []
  for (const t of craft.texts) {
    if (t.standard) continue
    if (!t.content.trim()) continue
    if (t.content.length > 4000) {
      errors.push(`工艺说明「${SECTION_LABELS[t.section] ?? t.section}」超过 4000 个字`)
      continue
    }
    texts.push({ section: t.section, content: t.content })
  }

  if (errors.length) return { ok: false, errors }

  return {
    ok: true,
    form: {
      sizeChart: keptRows,
      texts,
      packingMode: craft.packingMode || null,
    },
  }
}
