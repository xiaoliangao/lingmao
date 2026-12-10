import type {
  ImportField,
  ImportIssue,
  ImportPreview,
  ImportPreviewOptions,
  ImportPreviewRow,
  ImportPreviewSheet,
  ImportSourceColumn,
  ImportTableForm,
} from '@/types/excelImport'
import { readStorage, writeStorage } from '../utils/safeStorage.ts'

/**
 * 公共 Excel 导入对话框（RFC 034）的纯逻辑：
 * 预览地址拼接、表头签名、列对应合并与本机记忆、问题定位索引、筛选翻页、拼装 ImportTableForm、列宽计算。
 * 不碰 DOM、不依赖 Vue / Element Plus，可直接由 node --test 运行。
 */

export const IMPORT_PAGE_SIZE = 50
export const REMEMBERED_MAPPING_NOTE = '照上次的对法对了列'
const MAX_REMEMBERED_SIGNATURES = 20

/** 把 importUrl 路径末尾的 /import 换成 /import-preview，查询串和 hash 原样保留 */
export function buildPreviewUrl(importUrl: string): string {
  const match = /^([^?#]*)(.*)$/.exec(importUrl)
  if (!match) return importUrl
  const path = match[1] ?? ''
  const rest = match[2] ?? ''
  return `${path.replace(/\/import$/, '/import-preview')}${rest}`
}

/** 去掉查询串和 hash（记住列对应时按导入入口区分） */
export function stripImportQuery(importUrl: string): string {
  return importUrl.split(/[?#]/, 1)[0] ?? importUrl
}

/** ImportPreviewOptions.sheets 的键：一张表的导入用 "" */
export function sheetKey(name: string | null | undefined): string {
  return name ?? ''
}

/** 文件表头签名：按列下标顺序把各列表头连起来；空表或全空表头返回 ""（不记也不用） */
export function headerSignature(columns: readonly ImportSourceColumn[]): string {
  if (!columns.length) return ''
  const ordered = [...columns].sort((a, b) => a.index - b.index)
  if (ordered.every((c) => !c.header.trim())) return ''
  return ordered.map((c) => c.header).join('\u001f')
}

/** 从预览的 sheet 提取当前完整的字段 -> 列下标映射（没对上的是 null） */
export function extractSheetMapping(
  sheet: Pick<ImportPreviewSheet, 'fields' | 'columns'>,
): Record<string, number | null> {
  const colByField = new Map<string, number>()
  for (const col of sheet.columns) {
    if (col.field != null && !colByField.has(col.field)) {
      colByField.set(col.field, col.index)
    }
  }
  const mapping: Record<string, number | null> = {}
  for (const field of sheet.fields) {
    mapping[field.name] = colByField.has(field.name) ? colByField.get(field.name)! : null
  }
  return mapping
}

/**
 * 合并单处列对应改动，返回完整的字段 -> 列下标映射。
 * 同一文件列只能对一个字段（ImportSourceColumn.field 是单值）：把某列改配给 fieldName 时，原占用该列的字段自动置为 null。
 */
export function mergeSheetMapping(
  current: Record<string, number | null>,
  fieldName: string,
  columnIndex: number | null,
): Record<string, number | null> {
  const next: Record<string, number | null> = { ...current }
  if (columnIndex !== null) {
    for (const key of Object.keys(next)) {
      if (key !== fieldName && next[key] === columnIndex) {
        next[key] = null
      }
    }
  }
  next[fieldName] = columnIndex
  return next
}

/** 把记住的 mapping 按当前 sheet 的字段和列范围归一，保证合法、完整且不重复占用同一列 */
export function normalizeSavedMapping(
  saved: Record<string, number | null>,
  sheet: Pick<ImportPreviewSheet, 'fields' | 'columns'>,
): Record<string, number | null> {
  const base = extractSheetMapping(sheet)
  const validIndices = new Set(sheet.columns.map((c) => c.index))
  const claimed = new Set<number>()
  const result: Record<string, number | null> = {}

  for (const field of sheet.fields) {
    if (!Object.prototype.hasOwnProperty.call(saved, field.name)) continue
    const val = saved[field.name]
    if (val === null) {
      result[field.name] = null
    } else if (typeof val === 'number' && validIndices.has(val) && !claimed.has(val)) {
      result[field.name] = val
      claimed.add(val)
    }
  }

  for (const field of sheet.fields) {
    if (Object.prototype.hasOwnProperty.call(result, field.name)) continue
    const auto = base[field.name] ?? null
    if (auto !== null && !claimed.has(auto)) {
      result[field.name] = auto
      claimed.add(auto)
    } else {
      result[field.name] = null
    }
  }

  return result
}

/** 两份完整 mapping 是否完全一致 */
export function mappingsEqual(
  a: Record<string, number | null>,
  b: Record<string, number | null>,
): boolean {
  const keysA = Object.keys(a)
  const keysB = Object.keys(b)
  if (keysA.length !== keysB.length) return false
  return keysA.every((k) => Object.prototype.hasOwnProperty.call(b, k) && a[k] === b[k])
}

/** 下拉切换工作表的候选列表（当前认的页 + otherSheets，保序去重） */
export function sourceSheetOptions(
  sheet: Pick<ImportPreviewSheet, 'sourceSheet' | 'otherSheets'>,
): string[] {
  const result: string[] = []
  const seen = new Set<string>()
  const add = (name: string | null | undefined) => {
    if (!name || seen.has(name)) return
    seen.add(name)
    result.push(name)
  }
  add(sheet.sourceSheet)
  for (const other of sheet.otherSheets) add(other)
  return result
}

// ---------- 本机记住列对应（safeStorage，按 host + 账号 + 导入路径 + 表名分） ----------

export interface StorageAdapter {
  read: (key: string) => string | null
  write: (key: string, value: string | null) => boolean
}

const defaultStorage: StorageAdapter = {
  read: (key) => readStorage(key),
  write: (key, value) => writeStorage(key, value),
}

interface StoredMappingEntry {
  mapping: Record<string, number | null>
  updatedAt: number
}

export interface RememberedMappingScope {
  host: string
  userId?: string | number | null
  importUrl: string
  sheetName: string | null
  signature: string
}

export function mappingStorageKey(
  host: string,
  userId: string | number | null | undefined,
  importUrl: string,
  sheetName: string | null,
): string {
  return `lingmao-import-map:${host}:${userId ?? 'anonymous'}:${stripImportQuery(importUrl)}:${sheetKey(sheetName)}`
}

function readBucket(key: string, storage: StorageAdapter): Record<string, StoredMappingEntry> {
  try {
    const parsed: unknown = JSON.parse(storage.read(key) ?? 'null')
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return {}
    return parsed as Record<string, StoredMappingEntry>
  } catch {
    return {}
  }
}

function isValidMappingRecord(value: unknown): value is Record<string, number | null> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return false
  return Object.values(value as Record<string, unknown>).every(
    (v) => v === null || (typeof v === 'number' && Number.isInteger(v) && v >= 0),
  )
}

export function loadRememberedMapping(
  scope: RememberedMappingScope,
  storage: StorageAdapter = defaultStorage,
): Record<string, number | null> | null {
  if (!scope.signature) return null
  const key = mappingStorageKey(scope.host, scope.userId, scope.importUrl, scope.sheetName)
  const bucket = readBucket(key, storage)
  const entry = bucket[scope.signature]
  if (!entry || typeof entry !== 'object' || !isValidMappingRecord(entry.mapping)) return null
  return { ...entry.mapping }
}

export function saveRememberedMapping(
  scope: RememberedMappingScope & { mapping: Record<string, number | null>; now?: number },
  storage: StorageAdapter = defaultStorage,
): boolean {
  if (!scope.signature) return false
  const key = mappingStorageKey(scope.host, scope.userId, scope.importUrl, scope.sheetName)
  const bucket = readBucket(key, storage)
  bucket[scope.signature] = {
    mapping: { ...scope.mapping },
    updatedAt: scope.now ?? Date.now(),
  }

  const entries = Object.entries(bucket)
  if (entries.length > MAX_REMEMBERED_SIGNATURES) {
    entries.sort((a, b) => (b[1]?.updatedAt ?? 0) - (a[1]?.updatedAt ?? 0))
    const trimmed = Object.fromEntries(entries.slice(0, MAX_REMEMBERED_SIGNATURES))
    return storage.write(key, JSON.stringify(trimmed))
  }
  return storage.write(key, JSON.stringify(bucket))
}

/**
 * 首次自动预览回来后，检查各表是否命中本机记住的列对应且和后端认的不一致。
 * 有任一张表需要套用时返回新的 ImportPreviewOptions 和命中的 sheetKey 列表；否则返回 null。
 */
export function resolveRememberedOptions(
  preview: Pick<ImportPreview, 'sheets'>,
  lookup: (sheet: ImportPreviewSheet, signature: string) => Record<string, number | null> | null,
): { options: ImportPreviewOptions; matchedSheets: string[] } | null {
  const sheetsOption: NonNullable<ImportPreviewOptions['sheets']> = {}
  const matchedSheets: string[] = []

  for (const sheet of preview.sheets) {
    if (sheet.headerRow <= 0 || !sheet.columns.length) continue
    const sig = headerSignature(sheet.columns)
    if (!sig) continue
    const saved = lookup(sheet, sig)
    if (!saved) continue
    const normalized = normalizeSavedMapping(saved, sheet)
    const current = extractSheetMapping(sheet)
    if (mappingsEqual(normalized, current)) continue

    const sKey = sheetKey(sheet.name)
    sheetsOption[sKey] = {
      ...(sheet.sourceSheet ? { sourceSheet: sheet.sourceSheet } : {}),
      mapping: normalized,
    }
    matchedSheets.push(sKey)
  }

  if (!matchedSheets.length) return null
  return { options: { sheets: sheetsOption }, matchedSheets }
}

// ---------- 问题 → 格子 / 行号 / 整表的索引 ----------

export interface SheetIssueIndex {
  /** row === 0 或找不到对应行的整表问题，列在表格上方 */
  sheetIssues: ImportIssue[]
  /** 行号 -> 标在行号上的问题（column 为空或对不上字段） */
  rowIssues: Record<number, string[]>
  /** 行号 -> 字段名 -> 标在格子上的问题 */
  cellIssues: Record<number, Record<string, string[]>>
}

export interface ImportIssueIndex {
  /** 多表导入里归不到任何一张表的问题，列在最上方 */
  globalIssues: ImportIssue[]
  /** sheetKey -> 该表的问题索引 */
  bySheet: Record<string, SheetIssueIndex>
}

function emptySheetIssueIndex(): SheetIssueIndex {
  return { sheetIssues: [], rowIssues: {}, cellIssues: {} }
}

function resolveTargetSheet(
  sheets: readonly Pick<ImportPreviewSheet, 'name' | 'sourceSheet'>[],
  issueSheet: string | undefined,
): string | null {
  if (sheets.length === 1) {
    return sheetKey(sheets[0]!.name)
  }
  const target = issueSheet?.trim()
  if (!target) return null
  const byName = sheets.find((s) => s.name?.trim() === target)
  if (byName) return sheetKey(byName.name)
  const bySource = sheets.find((s) => s.sourceSheet?.trim() === target)
  if (bySource) return sheetKey(bySource.name)
  return null
}

/** 把后端返回的 ImportIssue[] 索引到具体表、行号、字段格子 */
export function indexImportIssues(
  sheets: readonly Pick<ImportPreviewSheet, 'name' | 'sourceSheet' | 'fields' | 'rows'>[],
  issues: readonly ImportIssue[],
  deletedBySheet: Record<string, ReadonlySet<number>> = {},
): ImportIssueIndex {
  const bySheet: Record<string, SheetIssueIndex> = {}
  const fieldSets = new Map<string, Set<string>>()
  const rowSets = new Map<string, Set<number>>()

  for (const sheet of sheets) {
    const sKey = sheetKey(sheet.name)
    bySheet[sKey] = emptySheetIssueIndex()
    fieldSets.set(sKey, new Set(sheet.fields.map((f) => f.name)))
    const deleted = deletedBySheet[sKey]
    rowSets.set(
      sKey,
      new Set(sheet.rows.filter((r) => !deleted?.has(r.row)).map((r) => r.row)),
    )
  }

  const globalIssues: ImportIssue[] = []

  for (const issue of issues) {
    const sKey = resolveTargetSheet(sheets, issue.sheet)
    if (sKey === null || !bySheet[sKey]) {
      globalIssues.push(issue)
      continue
    }
    const bucket = bySheet[sKey]!
    const rows = rowSets.get(sKey)!
    const fields = fieldSets.get(sKey)!

    if (issue.row <= 0 || !rows.has(issue.row)) {
      bucket.sheetIssues.push(issue)
      continue
    }

    const col = issue.column?.trim() ?? ''
    if (col && fields.has(col)) {
      const rowCells = (bucket.cellIssues[issue.row] ??= {})
      const list = (rowCells[col] ??= [])
      list.push(issue.message)
    } else {
      const list = (bucket.rowIssues[issue.row] ??= [])
      list.push(col ? `${col}：${issue.message}` : issue.message)
    }
  }

  return { globalIssues, bySheet }
}

export function getCellIssues(
  index: ImportIssueIndex,
  sKey: string,
  row: number,
  field: string,
): string[] {
  return index.bySheet[sKey]?.cellIssues[row]?.[field] ?? []
}

export function getRowIssues(
  index: ImportIssueIndex,
  sKey: string,
  row: number,
): string[] {
  return index.bySheet[sKey]?.rowIssues[row] ?? []
}

export function rowHasIssue(
  index: ImportIssueIndex,
  sKey: string,
  row: number,
): boolean {
  const sheet = index.bySheet[sKey]
  if (!sheet) return false
  if ((sheet.rowIssues[row]?.length ?? 0) > 0) return true
  const cells = sheet.cellIssues[row]
  if (!cells) return false
  return Object.values(cells).some((msgs) => msgs.length > 0)
}

/** 格子改过以后去掉它的红标（返回新的索引对象，不破坏原引用） */
export function clearCellIssues(
  index: ImportIssueIndex,
  sKey: string,
  row: number,
  field: string,
): ImportIssueIndex {
  const sheet = index.bySheet[sKey]
  if (!sheet?.cellIssues[row]?.[field]) return index

  const nextRowCells = { ...sheet.cellIssues[row] }
  delete nextRowCells[field]
  const nextCellIssues = { ...sheet.cellIssues }
  if (Object.keys(nextRowCells).length > 0) {
    nextCellIssues[row] = nextRowCells
  } else {
    delete nextCellIssues[row]
  }

  return {
    globalIssues: index.globalIssues,
    bySheet: {
      ...index.bySheet,
      [sKey]: {
        ...sheet,
        cellIssues: nextCellIssues,
      },
    },
  }
}

/** 删除一行后去掉该行的行级和格级问题 */
export function removeRowIssues(
  index: ImportIssueIndex,
  sKey: string,
  row: number,
): ImportIssueIndex {
  const sheet = index.bySheet[sKey]
  if (!sheet || (!sheet.rowIssues[row] && !sheet.cellIssues[row])) return index

  const nextRowIssues = { ...sheet.rowIssues }
  delete nextRowIssues[row]
  const nextCellIssues = { ...sheet.cellIssues }
  delete nextCellIssues[row]

  return {
    globalIssues: index.globalIssues,
    bySheet: {
      ...index.bySheet,
      [sKey]: {
        ...sheet,
        rowIssues: nextRowIssues,
        cellIssues: nextCellIssues,
      },
    },
  }
}

/** 统计某张表里有问题的行数 */
export function countSheetProblemRows(
  index: ImportIssueIndex,
  sKey: string,
  rows: readonly Pick<ImportPreviewRow, 'row'>[],
): number {
  let count = 0
  for (const r of rows) {
    if (rowHasIssue(index, sKey, r.row)) count++
  }
  return count
}

/** 统计未消除的问题总条数（用于 1003 "还有 N 处要改"） */
export function countTotalIssues(index: ImportIssueIndex): number {
  let total = index.globalIssues.length
  for (const sheet of Object.values(index.bySheet)) {
    total += sheet.sheetIssues.length
    for (const msgs of Object.values(sheet.rowIssues)) total += msgs.length
    for (const rowMap of Object.values(sheet.cellIssues)) {
      for (const msgs of Object.values(rowMap)) total += msgs.length
    }
  }
  return total
}

// ---------- 筛选、翻页、定位第一处问题 ----------

export function filterSheetRows<T extends Pick<ImportPreviewRow, 'row'>>(
  rows: readonly T[],
  index: ImportIssueIndex,
  sKey: string,
  onlyProblems: boolean,
): T[] {
  if (!onlyProblems) return [...rows]
  return rows.filter((r) => rowHasIssue(index, sKey, r.row))
}

export interface PaginatedResult<T> {
  items: T[]
  page: number
  total: number
  totalPages: number
}

export function paginateRows<T>(
  rows: readonly T[],
  page: number,
  pageSize = IMPORT_PAGE_SIZE,
): PaginatedResult<T> {
  const safeSize = Math.max(1, Math.floor(pageSize))
  const total = rows.length
  const totalPages = Math.max(1, Math.ceil(total / safeSize))
  const safePage = Math.min(Math.max(1, Math.floor(page || 1)), totalPages)
  const start = (safePage - 1) * safeSize
  return {
    items: rows.slice(start, start + safeSize),
    page: safePage,
    total,
    totalPages,
  }
}

export interface IssueLocation {
  sheetKey: string
  page: number
  row: number | null
}

/** 1003 后找第一处问题所在的页签和页码（按 sheets 顺序与表格当前展示顺序） */
export function findFirstIssueLocation(
  sheets: readonly Pick<ImportPreviewSheet, 'name'>[],
  rowsBySheet: Record<string, readonly Pick<ImportPreviewRow, 'row'>[]>,
  index: ImportIssueIndex,
  onlyProblems: boolean,
  pageSize = IMPORT_PAGE_SIZE,
): IssueLocation | null {
  const safeSize = Math.max(1, Math.floor(pageSize))
  for (const sheet of sheets) {
    const sKey = sheetKey(sheet.name)
    const visible = filterSheetRows(rowsBySheet[sKey] ?? [], index, sKey, onlyProblems)
    const idx = visible.findIndex((r) => rowHasIssue(index, sKey, r.row))
    if (idx >= 0) {
      return {
        sheetKey: sKey,
        page: Math.floor(idx / safeSize) + 1,
        row: visible[idx]!.row,
      }
    }
    if ((index.bySheet[sKey]?.sheetIssues.length ?? 0) > 0) {
      return { sheetKey: sKey, page: 1, row: null }
    }
  }
  return null
}

// ---------- 拼装 ImportTableForm ----------

export interface ImportTableEdits {
  /** sheetKey -> 已删除的 Excel 行号集合 */
  deletedBySheet?: Record<string, ReadonlySet<number>>
  /** sheetKey -> row -> field -> 改后的字 */
  cellEditsBySheet?: Record<string, Record<number, Record<string, string>>>
}

/** 取某张表未被删除的行 */
export function getActiveSheetRows(
  sheet: Pick<ImportPreviewSheet, 'name' | 'rows'>,
  deletedBySheet: Record<string, ReadonlySet<number>> = {},
): ImportPreviewRow[] {
  const deleted = deletedBySheet[sheetKey(sheet.name)]
  if (!deleted || deleted.size === 0) return sheet.rows
  return sheet.rows.filter((r) => !deleted.has(r.row))
}

/** 读取某个格子当前显示的字（有改动取改后的，否则取预览值） */
export function getEffectiveCellValue(
  row: Pick<ImportPreviewRow, 'row' | 'cells'>,
  field: string,
  sheetEdits?: Record<number, Record<string, string>>,
): string {
  const edited = sheetEdits?.[row.row]
  if (edited && Object.prototype.hasOwnProperty.call(edited, field)) {
    return edited[field] ?? ''
  }
  return row.cells[field] ?? ''
}

/** 拼出 POST importUrl 的 JSON body（去掉已删行、套用改过的格子、空格子不发、行号照带） */
export function buildImportTableForm(
  sheets: readonly Pick<ImportPreviewSheet, 'name' | 'rows'>[],
  edits: ImportTableEdits = {},
  fields?: Record<string, string>,
): ImportTableForm {
  const deletedBySheet = edits.deletedBySheet ?? {}
  const cellEditsBySheet = edits.cellEditsBySheet ?? {}

  const outSheets = sheets.map((sheet) => {
    const sKey = sheetKey(sheet.name)
    const deleted = deletedBySheet[sKey]
    const sheetEdits = cellEditsBySheet[sKey]
    const outRows: ImportPreviewRow[] = []

    for (const row of sheet.rows) {
      if (deleted?.has(row.row)) continue
      const merged: Record<string, string> = { ...row.cells }
      const rowEdits = sheetEdits?.[row.row]
      if (rowEdits) {
        for (const [k, v] of Object.entries(rowEdits)) {
          merged[k] = v
        }
      }
      const cells: Record<string, string> = {}
      for (const [k, v] of Object.entries(merged)) {
        if (typeof v === 'string' && v.trim() !== '') {
          cells[k] = v
        }
      }
      outRows.push({ row: row.row, cells })
    }

    return { name: sheet.name, rows: outRows }
  })

  const form: ImportTableForm = { sheets: outSheets }
  if (fields && Object.keys(fields).length > 0) {
    form.fields = { ...fields }
  }
  return form
}

// ---------- 列宽与展示辅助（照 CLAUDE.md：列都写 width，只留一列 min-width） ----------

export interface FieldColumnLayout {
  field: ImportField
  width?: number
  minWidth?: number
  isNum: boolean
}

const FLEX_NAME_RE = /(名称|全称|品名|款名|地址|备注|说明|描述|原因|规格)/

export function computeColumnLayout(fields: readonly ImportField[]): FieldColumnLayout[] {
  if (!fields.length) return []

  let flexIdx = fields.findIndex((f) => f.kind === 'text' && FLEX_NAME_RE.test(f.name))
  if (flexIdx < 0) flexIdx = fields.findIndex((f) => f.kind === 'text')
  if (flexIdx < 0) flexIdx = fields.length - 1

  return fields.map((field, idx) => {
    const headerMin = Math.min(220, field.name.length * 14 + 48)
    let base: number
    switch (field.kind) {
      case 'date':
        base = Math.max(136, headerMin)
        break
      case 'integer':
        base = Math.max(108, headerMin)
        break
      case 'decimal':
        base = Math.max(118, headerMin)
        break
      case 'choice':
        base = Math.max(138, headerMin)
        break
      default:
        base = Math.max(FLEX_NAME_RE.test(field.name) ? 180 : 144, headerMin)
        break
    }
    const isNum = field.kind === 'integer' || field.kind === 'decimal'
    return idx === flexIdx
      ? { field, minWidth: base, isNum }
      : { field, width: base, isNum }
  })
}

/** 校验 YYYY-MM-DD 合法日期（防止非法字串传进 el-date-picker 显示 Invalid Date） */
export function isValidIsoDate(value: string): boolean {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value)
  if (!m) return false
  const y = Number(m[1])
  const mo = Number(m[2])
  const d = Number(m[3])
  const dt = new Date(Date.UTC(y, mo - 1, d))
  return dt.getUTCFullYear() === y && dt.getUTCMonth() === mo - 1 && dt.getUTCDate() === d
}

/** 未认出表头时的空态提示语 */
export function emptySheetMessage(
  sheet: Pick<ImportPreviewSheet, 'headerRow' | 'optional' | 'sourceSheet'>,
): string | null {
  if (sheet.headerRow > 0) return null
  if (sheet.optional && !sheet.sourceSheet) return '文件里没有，不导'
  return '文件里没认出这张表'
}

/** 格式化顶部列出的整表 / 整批问题（row = 0 或未匹配行） */
export function formatTopIssue(issue: ImportIssue, includeSheet = false): string {
  const parts: string[] = []
  if (includeSheet && issue.sheet) parts.push(issue.sheet)
  if (issue.row > 0) parts.push(`第 ${issue.row} 行`)
  if (issue.column) parts.push(issue.column)
  return parts.length ? `${parts.join(' · ')}：${issue.message}` : issue.message
}
