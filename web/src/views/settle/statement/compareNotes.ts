import type { CompareResult, CompareRow } from '@/types/settle'

/**
 * 对账单比对差异说明的基准对比、草稿合并与冲突判断（issue #21）。
 * 不依赖 Vue / Element Plus，供单测直接运行。
 */

export interface CompareBatchInfo {
  comparedAt: string
  fileName: string
  keys: readonly string[]
}

export type CompareNoteRow = Pick<CompareRow, 'key' | 'note'>

export interface CompareNoteChange {
  key: string
  note: string | null
}

export interface MergeCompareNotesInput {
  /** 上次加载时服务器已存的说明（row.note ?? ''） */
  baseline: Readonly<Record<string, string>>
  /** 当前页面上的说明（全量或仅改动项均可；只处理存在于 baseline 且值不等于 baseline 的项） */
  drafts: Readonly<Record<string, string>>
  /** 最新加载回来的比对行 */
  nextRows: readonly CompareNoteRow[]
  /** 是否已换了比对批次（换过则一条草稿都不放回） */
  batchChanged: boolean
}

export interface MergeCompareNotesResult {
  /** 新的基准（服务器最新已存说明） */
  baseline: Record<string, string>
  /** 合并后应填入输入框的说明 */
  notes: Record<string, string>
  /** 同一处被别人改过（新服务器值 !== 旧基准，且与我的草稿不同）的 key，按 nextRows 顺序 */
  conflictKeys: string[]
  /** 合并后保留下来的草稿条数（notes[k] !== baseline[k]） */
  keptCount: number
  /** 未能放回的草稿条数（批次换了，或 key 已不在新结果里） */
  droppedCount: number
}

/** 按加载结果生成说明基准 */
export function buildCompareNoteBaseline(rows: readonly CompareNoteRow[]): Record<string, string> {
  const baseline: Record<string, string> = {}
  for (const row of rows) {
    baseline[row.key] = row.note ?? ''
  }
  return baseline
}

/** 提取用于判断批次变化的元信息 */
export function compareBatchOf(
  compare: (Pick<CompareResult, 'comparedAt' | 'fileName'> & { rows: readonly Pick<CompareRow, 'key'>[] }) | null | undefined,
): CompareBatchInfo | null {
  if (!compare) return null
  return {
    comparedAt: compare.comparedAt,
    fileName: compare.fileName,
    keys: compare.rows.map((r) => r.key),
  }
}

/** 判断比对批次是否变化：comparedAt 或 fileName 不同，或 key 集合整个换了（无交集） */
export function isCompareBatchChanged(prev: CompareBatchInfo | null, next: CompareBatchInfo | null): boolean {
  if (!prev) return false
  if (!next) return true
  if (prev.comparedAt !== next.comparedAt || prev.fileName !== next.fileName) return true
  if (prev.keys.length > 0 && next.keys.length > 0) {
    const nextKeys = new Set(next.keys)
    if (!prev.keys.some((k) => nextKeys.has(k))) return true
  }
  return false
}

/** 是否存在相对基准改过的说明 */
export function hasDirtyCompareNotes(
  rows: readonly Pick<CompareRow, 'key'>[],
  notes: Readonly<Record<string, string>>,
  baseline: Readonly<Record<string, string>>,
): boolean {
  return rows.some((r) => (notes[r.key] ?? '') !== (baseline[r.key] ?? ''))
}

/** 仅产出相对基准实际改动的行，用于保存说明接口 */
export function buildCompareNotePatch(
  rows: readonly Pick<CompareRow, 'key'>[],
  notes: Readonly<Record<string, string>>,
  baseline: Readonly<Record<string, string>>,
): CompareNoteChange[] {
  const patch: CompareNoteChange[] = []
  for (const row of rows) {
    const current = notes[row.key] ?? ''
    const base = baseline[row.key] ?? ''
    if (current === base) continue
    patch.push({ key: row.key, note: current.trim() || null })
  }
  return patch
}

/** 重新加载（或 1002 冲突重取）时，只把真正改过的草稿合回新结果 */
export function mergeCompareNotes(input: MergeCompareNotesInput): MergeCompareNotesResult {
  const { baseline: prevBaseline, drafts, nextRows, batchChanged } = input
  const nextBaseline = buildCompareNoteBaseline(nextRows)
  const nextNotes: Record<string, string> = { ...nextBaseline }

  const dirtyDrafts = new Map<string, string>()
  for (const [key, value] of Object.entries(drafts)) {
    if (!Object.hasOwn(prevBaseline, key)) continue
    if (value !== prevBaseline[key]) dirtyDrafts.set(key, value)
  }

  if (batchChanged) {
    return {
      baseline: nextBaseline,
      notes: nextNotes,
      conflictKeys: [],
      keptCount: 0,
      droppedCount: dirtyDrafts.size,
    }
  }

  const conflictKeys: string[] = []
  const matchedKeys = new Set<string>()
  let keptCount = 0

  for (const row of nextRows) {
    const key = row.key
    if (!dirtyDrafts.has(key) || matchedKeys.has(key)) continue
    matchedKeys.add(key)
    const draft = dirtyDrafts.get(key)!
    const oldBase = prevBaseline[key] ?? ''
    const newBase = nextBaseline[key] ?? ''
    if (draft === newBase) continue
    nextNotes[key] = draft
    keptCount += 1
    if (newBase !== oldBase) conflictKeys.push(key)
  }

  return {
    baseline: nextBaseline,
    notes: nextNotes,
    conflictKeys,
    keptCount,
    droppedCount: dirtyDrafts.size - matchedKeys.size,
  }
}

/** 把冲突 key 转成列表中的 1-based 序号文字（处数多只列前 maxShown 处） */
export function formatConflictPositions(
  rows: readonly Pick<CompareRow, 'key'>[],
  conflictKeys: readonly string[],
  maxShown = 3,
): string {
  const indexMap = new Map(rows.map((r, i) => [r.key, i + 1]))
  const nums = conflictKeys
    .map((k) => indexMap.get(k))
    .filter((n): n is number => n != null)
  if (!nums.length) return ''
  const head = nums.slice(0, maxShown).join('、')
  return nums.length > maxShown ? `${head} 等 ${nums.length}` : head
}
