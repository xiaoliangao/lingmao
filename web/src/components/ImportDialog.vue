<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, type ComponentPublicInstance } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useFileDrop } from '@/composables/useFileDrop'
import { useUserStore } from '@/stores/user'
import type {
  ImportField,
  ImportIssue,
  ImportPreview,
  ImportPreviewOptions,
  ImportPreviewRow,
  ImportPreviewSheet,
  ImportSourceColumn,
} from '@/types/excelImport'
import { withCompanyScope } from '@/utils/companyScope'
import { ErrorCode } from '@/utils/errorCodes'
import { formatFileSize } from '@/utils/format'
import { isComposing } from '@/utils/ime'
import { ApiError, download, http, MAX_UPLOAD_SIZE, upload } from '@/utils/request'
import { trackUnsavedForm } from '@/utils/uiHealth'
import BizErrorTable from './BizErrorTable.vue'
import {
  buildImportTableForm,
  buildPreviewUrl,
  clearCellIssues,
  computeColumnLayout,
  countSheetProblemRows,
  countTotalIssues,
  emptySheetMessage,
  extractSheetMapping,
  filterSheetRows,
  findFirstIssueLocation,
  formatTopIssue,
  getActiveSheetRows,
  getCellIssues,
  getEffectiveCellValue,
  getRowIssues,
  headerSignature,
  IMPORT_PAGE_SIZE,
  indexImportIssues,
  isValidIsoDate,
  loadRememberedMapping,
  mergeSheetMapping,
  paginateRows,
  REMEMBERED_MAPPING_NOTE,
  removeRowIssues,
  resolveRememberedOptions,
  saveRememberedMapping,
  sheetKey,
  sourceSheetOptions,
  type ImportIssueIndex,
} from './importTable'

interface ImportResult {
  total: number
  notes: ImportIssue[]
}

/**
 * Excel 导入（RFC 034）：选文件或拖进来（.xls / .xlsx）→ 后端认表 → 对话框里核对、改列对应、直接改格子 → JSON 发回去导入。
 * 后端有一行不对整批不导，1003 按 sheet + row + column 标回格子并翻到第一处问题；不弹全局错误清单。
 *
 *   <ImportDialog v-model="importVisible" title="导入供应商" template-url="/api/suppliers/import-template"
 *                 import-url="/api/suppliers/import" @success="search" />
 *
 * 一批共用的信息（需求订单导入的主体、订单类型、商品专员……）放 #head 插槽，显示成第一步；ready 为 false 时不让往下走：
 *
 *   <ImportDialog … :import-url="orderApi.importUrl(head)" :ready="headReady">
 *     <template #head><div class="form-grid">…</div></template>
 *   </ImportDialog>
 *
 * 导进一张单据里（盘点单、成品入库明细）：company-id 给这张单的主体，预览和导入都带上它。
 * 不该进地址栏的（账号导入的初始密码）放 fields，预览和导入都带。
 */
const props = withDefaults(defineProps<{
  title: string
  templateUrl: string
  importUrl: string
  ready?: boolean
  companyId?: string
  fields?: Record<string, string>
}>(), {
  ready: true,
  companyId: undefined,
  fields: undefined,
})
const emit = defineEmits<{ success: [total: number] }>()
const visible = defineModel<boolean>({ required: true })

const user = useUserStore()
const MAX_MB = MAX_UPLOAD_SIZE / 1024 / 1024
const IMPORT_TIMEOUT = 120_000
const UNMAP_CMD = '__UNMAP__'

// ---------- 基础状态 ----------
const fileInputRef = ref<HTMLInputElement>()
const file = ref<File | null>(null)
const downloading = ref(false)
const previewing = ref(false)
const importing = ref(false)
/** 非 1003 的接口报错或选文件校验错误 */
const errorMessage = ref('')
/** 提交导入遇到 1003 后，顶部提示"还有 N 处要改，改好再点导入" */
const importRejected = ref(false)
/** 导入完成条数；null 表示还没导成 */
const imported = ref<number | null>(null)
/** 导入成功时带回来的不拦导入的提示 */
const resultNotes = ref<ImportIssue[]>([])

// ---------- 预览与表格编辑状态（大表用 shallowRef + 稀疏改动映射，避免 5000 行整表深度代理） ----------
const preview = shallowRef<ImportPreview | null>(null)
const rememberedApplied = ref(false)
const notesCollapsed = ref(false)
const headExpanded = ref(false)
const activeSheetKey = ref('')
const onlyProblems = ref(false)
const pageBySheet = ref<Record<string, number>>({})
const issueIndex = shallowRef<ImportIssueIndex>({ globalIssues: [], bySheet: {} })
/** sheetKey -> 已删除的 Excel 行号集合 */
const deletedBySheet = shallowRef<Record<string, Set<number>>>({})
/** sheetKey -> row -> field -> 改后的字 */
const cellEditsBySheet = shallowRef<Record<string, Record<number, Record<string, string>>>>({})
/** 当前生效的预览选项（跨 sheet 累积，换列对应/换工作表时沿用） */
const currentOptions = shallowRef<ImportPreviewOptions>({})
/** 本次会话里用户在下拉里手动改过列对应的 sheetKey（导入成功后记住） */
const mappingEditedSheets = shallowRef<Set<string>>(new Set())
const sourceSheetChanged = ref(false)

/** 每次异步预览单调递增，关弹窗或新选文件时丢弃过期回包 */
let previewSeq = 0
let mounted = true

const busy = computed(() => previewing.value || importing.value)

const editedCellCount = computed(() => {
  let count = 0
  for (const sheetMap of Object.values(cellEditsBySheet.value)) {
    for (const rowMap of Object.values(sheetMap)) {
      count += Object.keys(rowMap).length
    }
  }
  return count
})

const deletedRowCount = computed(() => {
  let count = 0
  for (const set of Object.values(deletedBySheet.value)) count += set.size
  return count
})

/** 表里改过格子或删过行：换列对应 / 换工作表前提示会丢掉改动 */
const hasTableDataEdits = computed(() => editedCellCount.value > 0 || deletedRowCount.value > 0)

/** 改过格子、删过行、或者换过对法/工作表：关对话框前问"改过的表不要了？" */
const hasUnsavedChanges = computed(
  () =>
    visible.value &&
    imported.value === null &&
    preview.value !== null &&
    (hasTableDataEdits.value ||
      mappingEditedSheets.value.size > 0 ||
      sourceSheetChanged.value ||
      // 正在改的那一格还没提交（光标还在格子里就点了关）也算
      (editingCell.value !== null && editDraft.value !== editInitialValue.value)),
)

// ---------- 登记未保存修改（与 useUnsavedChanges 保持一致：路由/刷新/健康检查） ----------
const untrackUnsaved = trackUnsavedForm(() => hasUnsavedChanges.value)
function onBeforeUnload(event: BeforeUnloadEvent) {
  if (!hasUnsavedChanges.value) return
  event.preventDefault()
  event.returnValue = ''
}
onMounted(() => window.addEventListener('beforeunload', onBeforeUnload))
onBeforeUnmount(() => {
  mounted = false
  previewSeq++
  untrackUnsaved()
  window.removeEventListener('beforeunload', onBeforeUnload)
})

// ---------- 派生数据 ----------
const sheets = computed(() => preview.value?.sheets ?? [])
const isMultiSheet = computed(() => sheets.value.length > 1)

const activeSheet = computed<ImportPreviewSheet | null>(() => {
  if (!sheets.value.length) return null
  return sheets.value.find((s) => sheetKey(s.name) === activeSheetKey.value) ?? sheets.value[0] ?? null
})

const activeRowsBySheet = computed<Record<string, ImportPreviewRow[]>>(() => {
  const map: Record<string, ImportPreviewRow[]> = {}
  for (const s of sheets.value) {
    map[sheetKey(s.name)] = getActiveSheetRows(s, deletedBySheet.value)
  }
  return map
})

const activeRows = computed(() => (activeSheet.value ? activeRowsBySheet.value[sheetKey(activeSheet.value.name)] ?? [] : []))
const activeDeletedCount = computed(() => deletedBySheet.value[activeSheetKey.value]?.size ?? 0)
const activeSheetIssues = computed(() => issueIndex.value.bySheet[activeSheetKey.value]?.sheetIssues ?? [])
const activeProblemRowCount = computed(() =>
  activeSheet.value ? countSheetProblemRows(issueIndex.value, activeSheetKey.value, activeRows.value) : 0,
)
const activeFilteredRows = computed(() =>
  filterSheetRows(activeRows.value, issueIndex.value, activeSheetKey.value, onlyProblems.value),
)

const currentPage = computed(() => pageBySheet.value[activeSheetKey.value] ?? 1)
const paged = computed(() => paginateRows(activeFilteredRows.value, currentPage.value, IMPORT_PAGE_SIZE))
const currentPageModel = computed({
  get: () => paged.value.page,
  set: (p: number) => {
    closeCellEditor()
    pageBySheet.value = { ...pageBySheet.value, [activeSheetKey.value]: p }
  },
})

const activeColumnLayout = computed(() =>
  activeSheet.value ? computeColumnLayout(activeSheet.value.fields.filter((f) => !f.hidden)) : [],
)

const activeColumnByField = computed(() => {
  const map = new Map<string, ImportSourceColumn>()
  if (!activeSheet.value) return map
  for (const col of activeSheet.value.columns) {
    if (col.field != null && !map.has(col.field)) map.set(col.field, col)
  }
  return map
})

const activeEmptyMessage = computed(() => (activeSheet.value ? emptySheetMessage(activeSheet.value) : null))
const activeSourceOptions = computed(() => (activeSheet.value ? sourceSheetOptions(activeSheet.value) : []))

const displayNotes = computed(() => {
  const base = preview.value?.notes ?? []
  if (!rememberedApplied.value) return base
  return [...base, { level: 'info' as const, text: REMEMBERED_MAPPING_NOTE }]
})

const remainingTotalIssues = computed(() => countTotalIssues(issueIndex.value))
const importBannerTitle = computed(() =>
  importRejected.value && remainingTotalIssues.value > 0
    ? `还有 ${remainingTotalIssues.value} 处要改，改好再点导入`
    : '',
)

const totalRowCount = computed(() => {
  let total = 0
  for (const list of Object.values(activeRowsBySheet.value)) total += list.length
  return total
})

const canSubmitImport = computed(
  () => props.ready && Boolean(props.importUrl) && totalRowCount.value > 0 && !busy.value,
)

const dialogWidth = computed(() => (preview.value && imported.value === null ? '90vw' : 'min(600px, 94vw)'))

function tabMeta(sheet: ImportPreviewSheet): { badge: string; tone: 'danger' | 'warn' | 'muted' | null } {
  const sKey = sheetKey(sheet.name)
  const rows = activeRowsBySheet.value[sKey] ?? []
  const problemRows = countSheetProblemRows(issueIndex.value, sKey, rows)
  const sheetIssues = issueIndex.value.bySheet[sKey]?.sheetIssues.length ?? 0
  if (problemRows > 0) return { badge: `${problemRows} 行有问题`, tone: 'danger' }
  if (sheetIssues > 0) return { badge: `${sheetIssues} 处问题`, tone: 'danger' }
  if (sheet.headerRow === 0 && sheet.optional && !sheet.sourceSheet) return { badge: '不导', tone: 'muted' }
  if (sheet.headerRow === 0) return { badge: '未认出', tone: sheet.optional ? 'muted' : 'warn' }
  return { badge: '', tone: null }
}

// ---------- 重置与关闭守卫 ----------
function clearTableEdits() {
  closeCellEditor()
  deletedBySheet.value = {}
  cellEditsBySheet.value = {}
  importRejected.value = false
}

function reset() {
  previewSeq++
  closeCellEditor()
  file.value = null
  previewing.value = false
  importing.value = false
  errorMessage.value = ''
  importRejected.value = false
  imported.value = null
  resultNotes.value = []
  preview.value = null
  rememberedApplied.value = false
  notesCollapsed.value = false
  headExpanded.value = false
  activeSheetKey.value = ''
  onlyProblems.value = false
  pageBySheet.value = {}
  issueIndex.value = { globalIssues: [], bySheet: {} }
  deletedBySheet.value = {}
  cellEditsBySheet.value = {}
  currentOptions.value = {}
  mappingEditedSheets.value = new Set()
  sourceSheetChanged.value = false
}

async function confirmDiscardUnsaved(title: string, confirmButtonText: string): Promise<boolean> {
  if (!hasUnsavedChanges.value) return true
  try {
    await ElMessageBox.confirm('改过的表不要了？', title, {
      confirmButtonText,
      cancelButtonText: '继续改',
      confirmButtonClass: 'el-button--danger',
    })
    return true
  } catch {
    return false
  }
}

async function confirmDropEditsForRerecognize(): Promise<boolean> {
  if (!hasTableDataEdits.value) return true
  try {
    await ElMessageBox.confirm('重新认会丢掉改过的格子，换吗？', '重新认表', {
      confirmButtonText: '换',
      cancelButtonText: '取消',
      confirmButtonClass: 'el-button--danger',
    })
    return true
  } catch {
    return false
  }
}

function onBeforeClose(done: () => void) {
  if (busy.value) return
  if (!hasUnsavedChanges.value) {
    done()
    return
  }
  void confirmDiscardUnsaved('关闭导入', '不要了，关掉').then((ok) => {
    if (ok) done()
  })
}

async function requestClose() {
  if (busy.value) return
  if (await confirmDiscardUnsaved('关闭导入', '不要了，关掉')) {
    visible.value = false
  }
}

// ---------- 下载模板 ----------
async function downloadTemplate() {
  downloading.value = true
  try {
    await download(props.templateUrl, undefined, `${props.title}模板.xlsx`)
  } finally {
    downloading.value = false
  }
}

// ---------- 选文件与拖放（useFileDrop，无嵌套拖放区） ----------
function triggerPickFile() {
  if (!props.ready || busy.value) return
  fileInputRef.value?.click()
}

async function onRechooseFile() {
  if (busy.value) return
  if (!(await confirmDiscardUnsaved('更换文件', '换文件'))) return
  fileInputRef.value?.click()
}

function onFileInputChange(event: Event) {
  const input = event.target as HTMLInputElement
  const picked = input.files?.[0]
  input.value = ''
  if (picked) void takeFile(picked)
}

const drop = useFileDrop({
  accept: '.xls,.xlsx',
  disabled: () => !props.ready || busy.value,
  onFiles: (files) => {
    const picked = files[0]
    if (!picked) return
    if (files.length > 1) ElMessage.info(`一次认一个文件，正在认 ${picked.name}`)
    void takeFile(picked)
  },
})

async function takeFile(picked: File) {
  if (!props.ready || !props.importUrl) {
    errorMessage.value = '请先填完上面的必填项，再选择文件'
    return
  }
  errorMessage.value = ''
  if (!/\.(xls|xlsx)$/i.test(picked.name)) {
    errorMessage.value = `${picked.name} 不是 .xls 或 .xlsx 文件`
    return
  }
  if (picked.size > MAX_UPLOAD_SIZE) {
    errorMessage.value = `文件有 ${formatFileSize(picked.size)}，超过 ${MAX_MB}MB。请拆成几个文件分批导入`
    return
  }

  file.value = picked
  currentOptions.value = {}
  mappingEditedSheets.value = new Set()
  sourceSheetChanged.value = false
  rememberedApplied.value = false
  onlyProblems.value = false
  pageBySheet.value = {}
  clearTableEdits()

  await runPreview(picked, undefined, { applyRemembered: true, keepActiveTab: false })
}

// ---------- 预览请求 ----------
function callPreviewApi(targetFile: File, options?: ImportPreviewOptions): Promise<ImportPreview> {
  const previewUrl = buildPreviewUrl(props.importUrl)
  const formFields: Record<string, string> = { ...(props.fields ?? {}) }
  if (options?.sheets && Object.keys(options.sheets).length > 0) {
    formFields.options = JSON.stringify(options)
  }
  const send = () =>
    upload<ImportPreview>(previewUrl, targetFile, {
      silent: true,
      fields: Object.keys(formFields).length > 0 ? formFields : undefined,
    })
  return props.companyId ? withCompanyScope(props.companyId, send) : send()
}

function applyPreviewResult(
  result: ImportPreview,
  appliedOptions: ImportPreviewOptions,
  options: { keepActiveTab: boolean; remembered: boolean },
) {
  clearTableEdits()
  preview.value = result
  currentOptions.value = appliedOptions
  rememberedApplied.value = options.remembered
  issueIndex.value = indexImportIssues(result.sheets, result.errors ?? [])
  pageBySheet.value = {}

  const nextSheets = result.sheets
  const keepKey = options.keepActiveTab && nextSheets.some((s) => sheetKey(s.name) === activeSheetKey.value)
  if (!keepKey) {
    activeSheetKey.value = nextSheets.length ? sheetKey(nextSheets[0]!.name) : ''
  }
}

async function runPreview(
  targetFile: File,
  options: ImportPreviewOptions | undefined,
  cfg: { applyRemembered: boolean; keepActiveTab: boolean },
): Promise<boolean> {
  const seq = ++previewSeq
  previewing.value = true
  errorMessage.value = ''
  try {
    const first = await callPreviewApi(targetFile, options)
    if (!mounted || seq !== previewSeq) return false

    if (cfg.applyRemembered) {
      const host = location.host
      const userId = user.info?.id
      const remembered = resolveRememberedOptions(first, (sheet, sig) =>
        loadRememberedMapping({
          host,
          userId,
          importUrl: props.importUrl,
          sheetName: sheet.name,
          signature: sig,
        }),
      )
      if (remembered) {
        try {
          const second = await callPreviewApi(targetFile, remembered.options)
          if (!mounted || seq !== previewSeq) return false
          applyPreviewResult(second, remembered.options, { keepActiveTab: cfg.keepActiveTab, remembered: true })
          return true
        } catch (secondError) {
          if (!mounted || seq !== previewSeq) return false
          // 本机旧对法失效时不阻塞导入：回退到后端自动认表结果
          if (!(secondError instanceof ApiError)) throw secondError
        }
      }
    }

    applyPreviewResult(first, options ?? {}, {
      keepActiveTab: cfg.keepActiveTab,
      remembered: false,
    })
    return true
  } catch (error) {
    if (!mounted || seq !== previewSeq) return false
    if (!(error instanceof ApiError)) throw error
    errorMessage.value = error.message
    if (!preview.value) {
      file.value = null
    }
    return false
  } finally {
    if (mounted && seq === previewSeq) previewing.value = false
  }
}

// ---------- 换工作表 & 换列对应 ----------
async function onChangeSourceSheet(nextSourceSheet: string) {
  const sheet = activeSheet.value
  const currentFile = file.value
  if (!sheet || !currentFile || busy.value) return
  if (!nextSourceSheet || nextSourceSheet === sheet.sourceSheet) return

  if (!(await confirmDropEditsForRerecognize())) return

  const sKey = sheetKey(sheet.name)
  const nextOptions: ImportPreviewOptions = {
    sheets: {
      ...(currentOptions.value.sheets ?? {}),
      // 换工作表后旧表的列下标不再适用，清掉该表的 mapping，让后端按新页重新认
      [sKey]: { sourceSheet: nextSourceSheet },
    },
  }
  const ok = await runPreview(currentFile, nextOptions, { applyRemembered: false, keepActiveTab: true })
  if (ok) {
    sourceSheetChanged.value = true
    if (mappingEditedSheets.value.has(sKey)) {
      const nextEdited = new Set(mappingEditedSheets.value)
      nextEdited.delete(sKey)
      mappingEditedSheets.value = nextEdited
    }
  }
}

function matchedColumnFor(fieldName: string): ImportSourceColumn | undefined {
  return activeColumnByField.value.get(fieldName)
}

function mappingButtonText(fieldName: string): string {
  const col = matchedColumnFor(fieldName)
  if (!col) return '没对上'
  return `文件里的「${col.header || `第 ${col.index + 1} 列`}」`
}

function mappingButtonTitle(fieldName: string): string {
  const col = matchedColumnFor(fieldName)
  return col
    ? `当前对到：${col.header || `第 ${col.index + 1} 列`}，点击可更换`
    : '未对上文件里的列，点击选择'
}

async function onPickMapping(fieldName: string, command: number | string) {
  const sheet = activeSheet.value
  const currentFile = file.value
  if (!sheet || !currentFile || busy.value) return

  const nextColIdx = command === UNMAP_CMD ? null : Number(command)
  const currentMap = extractSheetMapping(sheet)
  if (currentMap[fieldName] === nextColIdx) return

  if (!(await confirmDropEditsForRerecognize())) return

  const mergedMapping = mergeSheetMapping(currentMap, fieldName, nextColIdx)
  const sKey = sheetKey(sheet.name)
  const prevSheetOpt = currentOptions.value.sheets?.[sKey]
  const sourceSheet = prevSheetOpt?.sourceSheet ?? sheet.sourceSheet ?? undefined
  const nextOptions: ImportPreviewOptions = {
    sheets: {
      ...(currentOptions.value.sheets ?? {}),
      [sKey]: {
        ...(sourceSheet ? { sourceSheet } : {}),
        mapping: mergedMapping,
      },
    },
  }

  const ok = await runPreview(currentFile, nextOptions, { applyRemembered: false, keepActiveTab: true })
  if (ok) {
    const nextEdited = new Set(mappingEditedSheets.value)
    nextEdited.add(sKey)
    mappingEditedSheets.value = nextEdited
  }
}

// ---------- 表格内懒编辑（平时只渲染纯文字，点击单格才挂载编辑控件） ----------
interface EditingCell {
  sheetKey: string
  row: number
  field: string
  kind: ImportField['kind']
}

const editingCell = ref<EditingCell | null>(null)
const editDraft = ref('')
const editInitialValue = ref('')
let skipBlurCommit = false
let editorComposing = false

type FocusableInput = HTMLInputElement | null
type SelectExpose = { focus?: () => void; toggleMenu?: () => void }
type DatePickerExpose = { focus?: () => void; handleOpen?: () => void }

const textInputEl = ref<FocusableInput>(null)
const selectComp = ref<SelectExpose | null>(null)
const datePickerComp = ref<DatePickerExpose | null>(null)

function setTextInputRef(el: Element | ComponentPublicInstance | null) {
  textInputEl.value = el instanceof HTMLInputElement ? el : null
}
function setSelectRef(el: Element | ComponentPublicInstance | null) {
  selectComp.value = el ? (el as unknown as SelectExpose) : null
}
function setDateRef(el: Element | ComponentPublicInstance | null) {
  datePickerComp.value = el ? (el as unknown as DatePickerExpose) : null
}

function isEditing(rowNo: number, fieldName: string): boolean {
  const cur = editingCell.value
  return !!cur && cur.sheetKey === activeSheetKey.value && cur.row === rowNo && cur.field === fieldName
}

function cellValue(row: ImportPreviewRow, fieldName: string): string {
  return getEffectiveCellValue(row, fieldName, cellEditsBySheet.value[activeSheetKey.value])
}

function cellErrors(rowNo: number, fieldName: string): string[] {
  return getCellIssues(issueIndex.value, activeSheetKey.value, rowNo, fieldName)
}

function cellIsEdited(rowNo: number, fieldName: string): boolean {
  const rowEdits = cellEditsBySheet.value[activeSheetKey.value]?.[rowNo]
  return !!rowEdits && Object.prototype.hasOwnProperty.call(rowEdits, fieldName)
}

function cellTitle(value: string, edited: boolean): string | undefined {
  if (edited) return value ? `${value}（已修改）` : '已清空（已修改）'
  return value || undefined
}

const dateEditValue = computed(() => (isValidIsoDate(editDraft.value) ? editDraft.value : ''))

function closeCellEditor() {
  editingCell.value = null
  editorComposing = false
}

function startEdit(row: ImportPreviewRow, field: ImportField) {
  if (busy.value) return
  if (isEditing(row.row, field.name)) return

  // 先提交上一格（如果是文本输入）
  if (editingCell.value && editingCell.value.kind !== 'choice' && editingCell.value.kind !== 'date') {
    applyCellCommit(editingCell.value.sheetKey, editingCell.value.row, editingCell.value.field, editDraft.value)
  }

  const val = cellValue(row, field.name)
  editDraft.value = val
  editInitialValue.value = val
  skipBlurCommit = false
  editorComposing = false
  editingCell.value = {
    sheetKey: activeSheetKey.value,
    row: row.row,
    field: field.name,
    kind: field.kind,
  }

  void nextTick(() => {
    if (field.kind === 'choice') {
      selectComp.value?.focus?.()
    } else if (field.kind === 'date') {
      datePickerComp.value?.handleOpen?.()
    } else {
      textInputEl.value?.focus()
      textInputEl.value?.select()
    }
  })
}

function applyCellCommit(sKey: string, rowNo: number, fieldName: string, nextValue: string) {
  if (nextValue === editInitialValue.value) return

  const prevSheets = cellEditsBySheet.value
  const prevSheetMap = prevSheets[sKey] ?? {}
  const prevRowMap = prevSheetMap[rowNo] ?? {}
  cellEditsBySheet.value = {
    ...prevSheets,
    [sKey]: {
      ...prevSheetMap,
      [rowNo]: {
        ...prevRowMap,
        [fieldName]: nextValue,
      },
    },
  }
  // 格子改过以后去掉红标，标成"改过"（导入时后端再查）
  issueIndex.value = clearCellIssues(issueIndex.value, sKey, rowNo, fieldName)
}

function commitTextEdit() {
  if (skipBlurCommit) {
    skipBlurCommit = false
    return
  }
  const cur = editingCell.value
  if (!cur) return
  skipBlurCommit = true
  applyCellCommit(cur.sheetKey, cur.row, cur.field, editDraft.value)
  closeCellEditor()
}

function onTextEnter(event: KeyboardEvent) {
  if (editorComposing || isComposing(event)) return
  event.preventDefault()
  event.stopPropagation()
  commitTextEdit()
}

function onTextEsc(event: KeyboardEvent) {
  event.preventDefault()
  event.stopPropagation()
  skipBlurCommit = true
  closeCellEditor()
}

function onTextTab(event: KeyboardEvent, row: ImportPreviewRow, fieldName: string) {
  const sheet = activeSheet.value
  if (!sheet) return
  const shown = sheet.fields.filter((f) => !f.hidden)
  const idx = shown.findIndex((f) => f.name === fieldName)
  const nextIdx = idx + (event.shiftKey ? -1 : 1)
  if (nextIdx < 0 || nextIdx >= shown.length) return
  event.preventDefault()
  commitTextEdit()
  startEdit(row, shown[nextIdx]!)
}

function onSelectChange(val: string | undefined) {
  const cur = editingCell.value
  if (!cur) return
  const next = val ?? ''
  editDraft.value = next
  applyCellCommit(cur.sheetKey, cur.row, cur.field, next)
  closeCellEditor()
}

function onSelectVisibleChange(open: boolean) {
  if (open) return
  const target = editingCell.value
  void nextTick(() => {
    if (
      editingCell.value &&
      target &&
      editingCell.value.sheetKey === target.sheetKey &&
      editingCell.value.row === target.row &&
      editingCell.value.field === target.field
    ) {
      closeCellEditor()
    }
  })
}

function onDateChange(val: string | null) {
  const cur = editingCell.value
  if (!cur) return
  const next = val ?? ''
  editDraft.value = next
  applyCellCommit(cur.sheetKey, cur.row, cur.field, next)
  closeCellEditor()
}

function onDateVisibleChange(open: boolean) {
  if (open) return
  const target = editingCell.value
  void nextTick(() => {
    if (
      editingCell.value &&
      target &&
      editingCell.value.sheetKey === target.sheetKey &&
      editingCell.value.row === target.row &&
      editingCell.value.field === target.field
    ) {
      closeCellEditor()
    }
  })
}

function onClearInvalidDate() {
  const cur = editingCell.value
  if (!cur) return
  applyCellCommit(cur.sheetKey, cur.row, cur.field, '')
  closeCellEditor()
}

// ---------- 删除行 / 切换页签 / 筛选 ----------
function onDeleteRow(sKey: string, rowNo: number) {
  if (busy.value) return
  closeCellEditor()
  const prev = deletedBySheet.value
  const nextSet = new Set(prev[sKey] ?? [])
  nextSet.add(rowNo)
  deletedBySheet.value = { ...prev, [sKey]: nextSet }
  issueIndex.value = removeRowIssues(issueIndex.value, sKey, rowNo)
}

function onTabChange() {
  closeCellEditor()
}

function onToggleOnlyProblems() {
  closeCellEditor()
  pageBySheet.value = { ...pageBySheet.value, [activeSheetKey.value]: 1 }
}

// ---------- 提交导入（JSON ImportTableForm） ----------
function persistEditedMappings() {
  if (!preview.value || mappingEditedSheets.value.size === 0) return
  const host = location.host
  const userId = user.info?.id
  for (const sheet of preview.value.sheets) {
    const sKey = sheetKey(sheet.name)
    if (!mappingEditedSheets.value.has(sKey)) continue
    const sig = headerSignature(sheet.columns)
    if (!sig) continue
    saveRememberedMapping({
      host,
      userId,
      importUrl: props.importUrl,
      sheetName: sheet.name,
      signature: sig,
      mapping: extractSheetMapping(sheet),
    })
  }
}

async function submitImport() {
  if (!preview.value || !canSubmitImport.value) return
  // 如果当前正聚焦在一个文本格子里，先提交改动
  if (editingCell.value && editingCell.value.kind !== 'choice' && editingCell.value.kind !== 'date') {
    commitTextEdit()
  } else {
    closeCellEditor()
  }

  importing.value = true
  errorMessage.value = ''
  importRejected.value = false
  try {
    // 表没动过、列也是全自动认的：传原文件（后端照同样的规则认，认出来和预览一样），物料"图片"列里的图才带得进去；
    // 改过格子、删过行、换过列或页的发这张表（JSON 带不了图片，预览里后端已经提示过）
    const original = file.value
    const untouched = original && !hasTableDataEdits.value && !Object.keys(currentOptions.value.sheets ?? {}).length
    const form = untouched
      ? null
      : buildImportTableForm(
          preview.value.sheets,
          {
            deletedBySheet: deletedBySheet.value,
            cellEditsBySheet: cellEditsBySheet.value,
          },
          props.fields,
        )
    const send = () =>
      form
        ? http.post<ImportResult>(props.importUrl, form, {
            silent: true,
            timeout: IMPORT_TIMEOUT,
          })
        : upload<ImportResult>(props.importUrl, original!, { silent: true, fields: props.fields })
    const result = await (props.companyId ? withCompanyScope(props.companyId, send) : send())
    persistEditedMappings()
    resultNotes.value = result.notes ?? []
    imported.value = result.total
    emit('success', result.total)
  } catch (error) {
    if (!(error instanceof ApiError)) throw error
    if (error.code === ErrorCode.IMPORT_INVALID && Array.isArray(error.data)) {
      const issues = error.data as ImportIssue[]
      issueIndex.value = indexImportIssues(preview.value.sheets, issues, deletedBySheet.value)
      if (issues.length > 0) {
        importRejected.value = true
        const first = findFirstIssueLocation(
          preview.value.sheets,
          activeRowsBySheet.value,
          issueIndex.value,
          onlyProblems.value,
          IMPORT_PAGE_SIZE,
        )
        if (first) {
          activeSheetKey.value = first.sheetKey
          pageBySheet.value = { ...pageBySheet.value, [first.sheetKey]: first.page }
        }
      } else {
        errorMessage.value = error.message
      }
    } else {
      errorMessage.value = error.message
    }
  } finally {
    importing.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="title"
    :width="dialogWidth"
    :top="preview && imported === null ? '4vh' : '8vh'"
    :close-on-click-modal="false"
    :close-on-press-escape="!busy"
    :show-close="!busy"
    :before-close="onBeforeClose"
    @open="reset"
  >
    <!-- 1. 导入完成 -->
    <template v-if="imported !== null">
      <div class="done">
        <el-icon class="done-icon"><CircleCheckFilled /></el-icon>
        <p>导入完成，共 <span class="num">{{ imported }}</span> 条。</p>
      </div>
      <template v-if="resultNotes.length">
        <p class="notes-title">有 <span class="num">{{ resultNotes.length }}</span> 条提示，不影响导入，请看一下：</p>
        <BizErrorTable :items="resultNotes" message-label="说明" />
      </template>
    </template>

    <!-- 2. 选文件 & 认表编辑（共用 #head 插槽，避免切换步骤时卸载表单控件） -->
    <template v-else>
      <input
        ref="fileInputRef"
        type="file"
        accept=".xls,.xlsx"
        hidden
        @change="onFileInputChange"
      />

      <!-- #head：选文件时作为第一步显示；进入预览后默认收起，可展开修改（未填齐时保持展开） -->
      <div
        v-if="$slots.head"
        v-show="!preview || headExpanded || !ready"
        class="head-box"
        :class="{ 'in-preview': !!preview }"
      >
        <p class="step-title">
          <span v-if="!preview" class="step-badge">1</span>
          先填这一批共用的信息
        </p>
        <slot name="head" />
      </div>

      <!-- 2a. 选文件 / 拖进来 -->
      <div v-if="!preview" class="pick-stage">
        <p v-if="$slots.head" class="step-title">
          <span class="step-badge">2</span>
          选择或拖入 Excel 文件
        </p>

        <div
          class="drop-zone"
          :class="{ dragging: drop.dragging.value, disabled: !ready || previewing }"
          :tabindex="ready && !previewing ? 0 : -1"
          role="button"
          :aria-disabled="!ready || previewing"
          v-on="drop.listeners"
          @click="triggerPickFile"
          @keydown.enter.prevent="triggerPickFile"
          @keydown.space.prevent="triggerPickFile"
        >
          <template v-if="previewing">
            <el-icon class="drop-icon is-loading"><Loading /></el-icon>
            <p class="drop-main">正在认表…</p>
            <p v-if="file" class="drop-sub">
              <span class="file-name">{{ file.name }}</span>
              <span class="num dim">{{ formatFileSize(file.size) }}</span>
            </p>
          </template>
          <template v-else>
            <el-icon class="drop-icon"><UploadFilled /></el-icon>
            <p v-if="!ready" class="drop-main dim">请先填完上面的必填项，再选择文件</p>
            <p v-else class="drop-main">把 .xls、.xlsx 文件拖到这里，或<em>点击选择</em></p>
            <p class="drop-sub">支持 .xls、.xlsx，{{ MAX_MB }}MB、5000 行以内；现成的表直接拖进来，认出来后在表里改好再导。</p>
          </template>
          <div v-if="drop.dragging.value" class="drop-mask">松开就开始认表</div>
        </div>

        <div class="tpl-row">
          <span class="dim">没有现成的表？</span>
          <el-button link type="primary" :loading="downloading" @click="downloadTemplate">下载模板</el-button>
        </div>

        <el-alert v-if="errorMessage" class="alert" type="error" :title="errorMessage" :closable="false" show-icon />
      </div>

      <!-- 2b. 认出来的表 -->
      <div v-else v-loading="previewing" element-loading-text="正在认表…" class="preview-stage">
        <!-- 认出来的说明卡（风格照 CraftTab.vue） -->
        <section class="import-card">
          <div class="import-head">
            <strong>认出来的</strong>
            <span v-if="file" class="dim fname" :title="file.name">{{ file.name }}</span>
            <span v-if="file" class="dim num fsize">{{ formatFileSize(file.size) }}</span>
            <span class="gap" />
            <el-button
              v-if="$slots.head"
              link
              size="small"
              @click="headExpanded = !headExpanded"
            >
              {{ headExpanded || !ready ? '收起共用信息' : '共用信息' }}
            </el-button>
            <el-button link size="small" :disabled="busy" @click="onRechooseFile">换个文件</el-button>
            <el-button
              v-if="displayNotes.length"
              link
              size="small"
              @click="notesCollapsed = !notesCollapsed"
            >
              {{ notesCollapsed ? '展开' : '收起' }}
            </el-button>
          </div>
          <div v-if="!notesCollapsed && displayNotes.length" class="import-body">
            <ul class="import-notes">
              <li v-for="(n, i) in displayNotes" :key="i" :class="n.level">{{ n.text }}</li>
            </ul>
          </div>
        </section>

        <!-- 1003 总提示 / 其他接口报错 / 跨表全局问题 -->
        <el-alert
          v-if="importBannerTitle"
          class="alert"
          type="error"
          :title="importBannerTitle"
          :closable="false"
          show-icon
        />
        <el-alert
          v-else-if="errorMessage"
          class="alert"
          type="error"
          :title="errorMessage"
          :closable="false"
          show-icon
        />

        <ul v-if="issueIndex.globalIssues.length" class="top-issues">
          <li v-for="(issue, i) in issueIndex.globalIssues" :key="i">
            {{ formatTopIssue(issue, true) }}
          </li>
        </ul>

        <!-- 几张表的页签 -->
        <el-tabs
          v-if="isMultiSheet"
          v-model="activeSheetKey"
          class="sheet-tabs"
          @tab-change="onTabChange"
        >
          <el-tab-pane v-for="(s, idx) in sheets" :key="sheetKey(s.name)" :name="sheetKey(s.name)">
            <template #label>
              <span class="tab-label">
                <span>{{ s.name || `工作表 ${idx + 1}` }}</span>
                <span v-if="tabMeta(s).badge" class="tab-badge" :class="tabMeta(s).tone">
                  · {{ tabMeta(s).badge }}
                </span>
              </span>
            </template>
          </el-tab-pane>
        </el-tabs>

        <!-- 当前表的小结、只看有问题的行、切换工作表 -->
        <template v-if="activeSheet">
          <div class="sheet-bar">
            <div class="sheet-summary">
              <template v-if="activeSheet.headerRow > 0">
                <span>共 <strong class="num">{{ activeRows.length }}</strong> 行</span>
                <span v-if="activeDeletedCount > 0" class="dim">（已删 <span class="num">{{ activeDeletedCount }}</span> 行）</span>
                <span class="sep">·</span>
                <span v-if="activeProblemRowCount > 0" class="summary-bad">
                  <strong class="num">{{ activeProblemRowCount }}</strong> 行有问题
                </span>
                <span v-else-if="activeSheetIssues.length > 0" class="summary-bad">
                  <strong class="num">{{ activeSheetIssues.length }}</strong> 处整表问题
                </span>
                <span v-else class="summary-ok">没有问题</span>
                <label class="only-toggle">
                  <el-switch
                    v-model="onlyProblems"
                    size="small"
                    :disabled="busy"
                    @change="onToggleOnlyProblems"
                  />
                  <span>只看有问题的行</span>
                </label>
              </template>
              <span v-else class="dim">{{ activeEmptyMessage }}</span>
            </div>

            <div v-if="activeSheet.otherSheets.length > 0" class="sheet-picker">
              <span class="dim">工作表</span>
              <el-select
                :model-value="activeSheet.sourceSheet ?? ''"
                size="small"
                filterable
                :disabled="busy"
                placeholder="选择工作表"
                class="sheet-select"
                @change="onChangeSourceSheet"
              >
                <el-option
                  v-for="sheetName in activeSourceOptions"
                  :key="sheetName"
                  :label="sheetName"
                  :value="sheetName"
                />
              </el-select>
            </div>
          </div>

          <!-- row = 0（或无法对应具体行）的整表问题 -->
          <ul v-if="activeSheetIssues.length" class="top-issues">
            <li v-for="(issue, i) in activeSheetIssues" :key="i">
              {{ formatTopIssue(issue, false) }}
            </li>
          </ul>

          <!-- 未认出表头 -->
          <div v-if="activeSheet.headerRow === 0" class="empty-sheet">
            <p class="empty-sheet-msg">{{ activeEmptyMessage }}</p>
            <p v-if="activeSheet.otherSheets.length > 0" class="dim empty-sheet-hint">
              可以在右上方切换文件里的其他工作表重新认。
            </p>
            <el-button
              v-else-if="!activeSheet.optional"
              link
              type="primary"
              :loading="downloading"
              @click="downloadTemplate"
            >
              没有现成的表？下载模板
            </el-button>
          </div>

          <!-- 认出来的可编辑表 -->
          <template v-else>
            <el-table
              :key="activeSheetKey"
              :data="paged.items"
              :row-key="(r: ImportPreviewRow) => String(r.row)"
              max-height="min(50vh, 460px)"
              scrollbar-always-on
              class="preview-table"
              :empty-text="onlyProblems ? '当前没有有问题的行，关闭「只看有问题的行」可查看全部' : '这张表没有数据行'"
            >
              <!-- 第一列：Excel 行号（固定左；行级问题标在行号上） -->
              <el-table-column
                label="行号"
                width="72"
                fixed="left"
                align="right"
                header-align="right"
                class-name="num"
                :show-overflow-tooltip="false"
              >
                <template #default="{ row }">
                  <el-tooltip
                    v-if="getRowIssues(issueIndex, activeSheetKey, (row as ImportPreviewRow).row).length"
                    :content="getRowIssues(issueIndex, activeSheetKey, (row as ImportPreviewRow).row).join('；')"
                    placement="top"
                    :show-after="150"
                  >
                    <div class="row-no is-error num">{{ (row as ImportPreviewRow).row }}</div>
                  </el-tooltip>
                  <div v-else class="row-no num">{{ (row as ImportPreviewRow).row }}</div>
                </template>
              </el-table-column>

              <!-- 各字段列：按 fields 顺序；只留一列 min-width，其余定宽 width -->
              <el-table-column
                v-for="col in activeColumnLayout"
                :key="`${activeSheetKey}:${col.field.name}`"
                :width="col.width"
                :min-width="col.minWidth"
                :align="col.isNum ? 'right' : 'left'"
                header-align="left"
                :class-name="col.isNum ? 'num' : undefined"
                :show-overflow-tooltip="false"
              >
                <template #header>
                  <div class="th-box">
                    <div class="th-field" :title="col.field.name">
                      <span class="th-field-name">{{ col.field.name }}</span>
                      <span v-if="col.field.required" class="req">*</span>
                    </div>
                    <el-dropdown
                      trigger="click"
                      max-height="280"
                      :disabled="busy"
                      @command="(cmd: number | string) => onPickMapping(col.field.name, cmd)"
                    >
                      <button
                        type="button"
                        class="th-map-btn"
                        :class="{
                          unmatched: !matchedColumnFor(col.field.name),
                          'unmatched-req': !matchedColumnFor(col.field.name) && col.field.required,
                        }"
                        :title="mappingButtonTitle(col.field.name)"
                        @click.stop
                      >
                        <span class="th-map-text">{{ mappingButtonText(col.field.name) }}</span>
                        <el-icon class="th-map-arrow"><ArrowDown /></el-icon>
                      </button>
                      <template #dropdown>
                        <el-dropdown-menu>
                          <el-dropdown-item
                            v-for="src in activeSheet.columns"
                            :key="src.index"
                            :command="src.index"
                          >
                            <span class="map-opt">
                              <span class="map-opt-name">{{ src.header || `第 ${src.index + 1} 列` }}</span>
                              <span v-if="src.field === col.field.name" class="map-opt-tag current">当前</span>
                              <span v-else-if="src.field" class="map-opt-tag used">已对「{{ src.field }}」</span>
                            </span>
                          </el-dropdown-item>
                          <el-dropdown-item
                            :command="UNMAP_CMD"
                            :divided="activeSheet.columns.length > 0"
                          >
                            <span class="map-opt">
                              <span class="map-opt-name">不导这一列</span>
                              <span v-if="!matchedColumnFor(col.field.name)" class="map-opt-tag current">当前</span>
                            </span>
                          </el-dropdown-item>
                        </el-dropdown-menu>
                      </template>
                    </el-dropdown>
                  </div>
                </template>

                <template #default="{ row }">
                  <!-- 正在编辑的唯一一格 -->
                  <template v-if="isEditing((row as ImportPreviewRow).row, col.field.name)">
                    <el-select
                      v-if="col.field.kind === 'choice'"
                      :ref="setSelectRef"
                      :model-value="editDraft"
                      size="small"
                      filterable
                      clearable
                      automatic-dropdown
                      placeholder="选择"
                      class="cell-editor"
                      @update:model-value="onSelectChange"
                      @visible-change="onSelectVisibleChange"
                      @keydown.esc.stop="closeCellEditor"
                    >
                      <el-option
                        v-for="opt in col.field.options"
                        :key="opt"
                        :label="opt"
                        :value="opt"
                      />
                    </el-select>

                    <div v-else-if="col.field.kind === 'date'" class="date-editor-wrap">
                      <el-date-picker
                        :ref="setDateRef"
                        :model-value="dateEditValue"
                        type="date"
                        size="small"
                        format="YYYY-MM-DD"
                        value-format="YYYY-MM-DD"
                        clearable
                        :placeholder="editDraft && !isValidIsoDate(editDraft) ? `原值：${editDraft}` : '选择日期'"
                        class="cell-editor"
                        @update:model-value="onDateChange"
                        @visible-change="onDateVisibleChange"
                      />
                      <button
                        v-if="editDraft && !isValidIsoDate(editDraft)"
                        type="button"
                        class="clear-bad-date"
                        title="清空当前非法日期"
                        @mousedown.prevent
                        @click.stop="onClearInvalidDate"
                      >
                        清空
                      </button>
                    </div>

                    <div v-else class="cell-box is-editing" :class="{ 'is-num': col.isNum }">
                      <input
                        :ref="setTextInputRef"
                        v-model="editDraft"
                        type="text"
                        class="cell-input"
                        :class="{ num: col.isNum }"
                        :inputmode="col.field.kind === 'integer' ? 'numeric' : col.field.kind === 'decimal' ? 'decimal' : undefined"
                        :aria-label="col.field.name"
                        @compositionstart="editorComposing = true"
                        @compositionend="editorComposing = false"
                        @blur="commitTextEdit"
                        @keydown.enter="onTextEnter"
                        @keydown.esc="onTextEsc"
                        @keydown.tab="onTextTab($event, row as ImportPreviewRow, col.field.name)"
                        @click.stop
                      />
                    </div>
                  </template>

                  <!-- 平时只显示字（有红标时挂 tooltip 看原因） -->
                  <template v-else>
                    <el-tooltip
                      v-if="cellErrors((row as ImportPreviewRow).row, col.field.name).length"
                      :content="cellErrors((row as ImportPreviewRow).row, col.field.name).join('；')"
                      placement="top"
                      :show-after="150"
                    >
                      <div
                        class="cell-box is-error"
                        :class="{
                          'is-num': col.isNum,
                          'is-empty': !cellValue(row as ImportPreviewRow, col.field.name),
                        }"
                        @click="startEdit(row as ImportPreviewRow, col.field)"
                      >
                        <span class="cell-text">{{ cellValue(row as ImportPreviewRow, col.field.name) || '空' }}</span>
                      </div>
                    </el-tooltip>

                    <div
                      v-else
                      class="cell-box"
                      :class="{
                        'is-edited': cellIsEdited((row as ImportPreviewRow).row, col.field.name),
                        'is-num': col.isNum,
                      }"
                      :title="cellTitle(cellValue(row as ImportPreviewRow, col.field.name), cellIsEdited((row as ImportPreviewRow).row, col.field.name))"
                      @click="startEdit(row as ImportPreviewRow, col.field)"
                    >
                      <span class="cell-text">{{ cellValue(row as ImportPreviewRow, col.field.name) }}</span>
                    </div>
                  </template>
                </template>
              </el-table-column>

              <!-- 最后一列：删除（固定右） -->
              <el-table-column
                label=""
                width="68"
                fixed="right"
                align="center"
                header-align="center"
                :show-overflow-tooltip="false"
              >
                <template #default="{ row }">
                  <el-button
                    link
                    type="danger"
                    size="small"
                    :disabled="busy"
                    @click="onDeleteRow(activeSheetKey, (row as ImportPreviewRow).row)"
                  >
                    删除
                  </el-button>
                </template>
              </el-table-column>
            </el-table>

            <el-pagination
              v-if="paged.total > IMPORT_PAGE_SIZE"
              v-model:current-page="currentPageModel"
              class="table-pager"
              layout="total, prev, pager, next"
              :page-size="IMPORT_PAGE_SIZE"
              :total="paged.total"
              size="small"
            />
          </template>
        </template>
      </div>
    </template>

    <template #footer>
      <el-button v-if="imported !== null" type="primary" @click="visible = false">完成</el-button>
      <template v-else-if="preview">
        <el-button :disabled="busy" @click="requestClose">取消</el-button>
        <el-button type="primary" :disabled="!canSubmitImport" :loading="importing" @click="submitImport">
          导入 {{ totalRowCount }} 行
        </el-button>
      </template>
      <template v-else>
        <el-button :disabled="previewing" @click="requestClose">取消</el-button>
      </template>
    </template>
  </el-dialog>
</template>

<style scoped>
.head-box {
  margin-bottom: 18px;
}

.head-box.in-preview {
  padding: 12px 14px 4px;
  margin-bottom: 12px;
  background: var(--lm-subtle);
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius);
}

.step-title {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 0 10px;
  font-weight: 600;
  line-height: 22px;
}

.step-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  font-size: 12px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--lm-accent-2);
  background: var(--lm-accent-bg);
  border: 1px solid var(--lm-accent-line);
  border-radius: 50%;
}

.drop-zone {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  min-height: 152px;
  padding: 24px 20px;
  text-align: center;
  cursor: pointer;
  background: var(--lm-greige-2);
  border: 1px dashed var(--lm-line-strong);
  border-radius: var(--lm-radius-panel);
  transition: background 0.14s var(--lm-ease), border-color 0.14s var(--lm-ease);
}

.drop-zone:hover:not(.disabled),
.drop-zone.dragging:not(.disabled) {
  background: var(--lm-accent-bg);
  border-color: var(--lm-accent);
}

.drop-zone.disabled {
  cursor: not-allowed;
  opacity: 0.72;
}

.drop-icon {
  margin-bottom: 8px;
  font-size: 36px;
  color: var(--lm-faint);
}

.drop-main {
  margin: 0;
  font-size: 13.5px;
  color: var(--lm-ink);
}

.drop-main em {
  font-style: normal;
  font-weight: 500;
  color: var(--lm-accent);
}

.drop-sub {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--lm-muted);
}

.file-name {
  margin-right: 8px;
  font-weight: 600;
  color: var(--lm-ink);
  word-break: break-all;
}

.tpl-row {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 2px;
  margin-top: 12px;
  font-size: 12.5px;
}

.alert {
  margin-top: 10px;
}

/* ---------- 认出来的（风格对齐 CraftTab.vue） ---------- */
.preview-stage {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
}

.import-card {
  padding: 10px 14px;
  background: var(--lm-subtle);
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius);
}

.import-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.fname {
  max-width: 360px;
  overflow: hidden;
  font-size: 12.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.fsize {
  font-size: 12px;
}

.gap {
  flex: 1;
}

.import-body {
  max-height: 112px;
  padding-top: 8px;
  margin-top: 8px;
  overflow-y: auto;
  border-top: 1px solid var(--lm-line-soft);
}

.import-notes {
  padding-left: 20px;
  margin: 0;
  font-size: 12.5px;
  line-height: 1.6;
}

.import-notes li + li {
  margin-top: 2px;
}

.import-notes li.ok::marker {
  color: var(--lm-done-text);
  content: '✓  ';
}

.import-notes li.info::marker {
  color: var(--lm-muted);
  content: '·  ';
}

.import-notes li.warn {
  color: var(--lm-pending-text);
}

.import-notes li.warn::marker {
  content: '!  ';
}

/* 顶部整表 / 跨表问题（row = 0） */
.top-issues {
  padding: 8px 12px 8px 26px;
  margin: 0;
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--lm-danger-text);
  background: var(--lm-danger-bg);
  border: 1px solid var(--lm-danger-line);
  border-radius: var(--lm-radius);
}

.top-issues li + li {
  margin-top: 2px;
}

/* 多表页签 */
.sheet-tabs {
  --el-tabs-header-height: 34px;
}

.sheet-tabs :deep(.el-tabs__header) {
  margin: 0;
}

.tab-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.tab-badge {
  font-size: 12px;
  font-weight: 500;
}

.tab-badge.danger {
  color: var(--lm-danger-text);
}

.tab-badge.warn {
  color: var(--lm-pending-text);
}

.tab-badge.muted {
  color: var(--lm-muted);
}

/* 当前表的小结与工具条 */
.sheet-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 14px;
  font-size: 12.5px;
}

.sheet-summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.sep {
  color: var(--lm-muted);
}

.summary-bad {
  color: var(--lm-danger-text);
}

.summary-ok {
  color: var(--lm-done-text);
}

.only-toggle {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-left: 10px;
  color: var(--lm-ink-2);
  cursor: pointer;
  user-select: none;
}

.sheet-picker {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.sheet-select {
  width: 190px;
}

/* 未认出表头的空状态 */
.empty-sheet {
  padding: 40px 20px;
  text-align: center;
  background: var(--lm-subtle);
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius);
}

.empty-sheet-msg {
  margin: 0;
  font-size: 14px;
  font-weight: 500;
  color: var(--lm-ink-2);
}

.empty-sheet-hint {
  margin: 6px 0 0;
  font-size: 12.5px;
}

/* ---------- 认出来的表格与双行表头 ---------- */
.preview-table {
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius);
}

.preview-table :deep(th.el-table__cell) {
  padding: 6px 0;
  vertical-align: top;
}

.preview-table :deep(th.el-table__cell .cell) {
  line-height: 1.35;
}

.preview-table :deep(td.el-table__cell) {
  padding: 4px 0;
}

.th-box {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}

.th-field {
  display: flex;
  align-items: center;
  min-width: 0;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--lm-ink);
}

.th-field-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.req {
  flex: none;
  margin-left: 2px;
  color: var(--lm-danger-text);
}

.th-map-btn {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  max-width: 100%;
  padding: 1px 4px;
  margin-left: -4px;
  font: inherit;
  font-size: 11.5px;
  font-weight: 400;
  color: var(--lm-muted);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--lm-radius-sm);
  transition: background 0.12s var(--lm-ease), color 0.12s var(--lm-ease);
}

.th-map-btn:hover {
  color: var(--lm-ink);
  background: var(--lm-sunken);
}

.th-map-btn.unmatched {
  color: var(--lm-muted);
}

.th-map-btn.unmatched-req {
  font-weight: 500;
  color: var(--lm-danger-text);
}

.th-map-btn.unmatched-req:hover {
  color: var(--lm-danger-text);
  background: var(--lm-danger-bg);
}

.th-map-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.th-map-arrow {
  flex: none;
  font-size: 11px;
}

.map-opt {
  display: inline-flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  width: 100%;
}

.map-opt-name {
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.map-opt-tag {
  flex: none;
  font-size: 11.5px;
}

.map-opt-tag.current {
  font-weight: 600;
  color: var(--lm-accent-2);
}

.map-opt-tag.used {
  color: var(--lm-muted);
}

/* 行号列 */
.row-no {
  padding: 2px 6px;
  margin: 0 -6px;
  line-height: 24px;
  color: var(--lm-muted);
  border-radius: var(--lm-radius-sm);
}

.row-no.is-error {
  font-weight: 600;
  color: var(--lm-danger-text);
  background: var(--lm-danger-bg);
  box-shadow: inset 0 0 0 1px var(--lm-danger-line);
}

/* 格子展示与编辑态 */
.cell-box {
  display: flex;
  align-items: center;
  min-width: 0;
  min-height: 28px;
  padding: 0 6px;
  margin: 0 -6px;
  cursor: text;
  border-radius: var(--lm-radius-sm);
  transition: box-shadow 0.12s var(--lm-ease), background 0.12s var(--lm-ease);
}

.cell-box.is-num {
  justify-content: flex-end;
}

.cell-box:hover:not(.is-editing) {
  box-shadow: inset 0 0 0 1px var(--lm-line-strong);
}

.cell-box.is-error {
  color: var(--lm-danger-text);
  background: var(--lm-danger-bg);
  box-shadow: inset 0 0 0 1px var(--lm-danger-line);
}

.cell-box.is-error:hover {
  box-shadow: inset 0 0 0 1px var(--lm-danger-text);
}

.cell-box.is-error.is-empty .cell-text {
  font-size: 12px;
  opacity: 0.85;
}

.cell-box.is-edited {
  color: var(--lm-accent-2);
  background: var(--lm-accent-bg);
  box-shadow: inset 0 0 0 1px var(--lm-accent-line);
}

.cell-box.is-editing {
  background: var(--lm-paper);
  box-shadow: inset 0 0 0 2px var(--lm-accent);
}

.cell-text {
  display: block;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cell-input {
  width: 100%;
  min-width: 0;
  height: 24px;
  padding: 0;
  font: inherit;
  color: var(--lm-ink);
  background: transparent;
  border: 0;
  outline: none;
}

.cell-box.is-num .cell-input {
  text-align: right;
}

.cell-editor {
  width: 100%;
}

.date-editor-wrap {
  display: flex;
  align-items: center;
  gap: 4px;
  width: 100%;
}

.clear-bad-date {
  flex: none;
  padding: 2px 4px;
  font: inherit;
  font-size: 11.5px;
  color: var(--lm-danger-text);
  cursor: pointer;
  background: var(--lm-danger-bg);
  border: 1px solid var(--lm-danger-line);
  border-radius: var(--lm-radius-sm);
}

.table-pager {
  justify-content: flex-end;
  padding: 4px 0 0;
}

/* ---------- 导入完成 ---------- */
.done {
  padding: 24px 0 8px;
  text-align: center;
}

.done-icon {
  font-size: 48px;
  color: var(--lm-done-text);
}

.done p {
  margin: 12px 0 0;
  font-size: 15px;
}

.notes-title {
  margin: 20px 0 8px;
  font-size: 13px;
  color: var(--lm-muted);
}
</style>
