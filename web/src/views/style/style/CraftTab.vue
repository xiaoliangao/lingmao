<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { sizeGroupApi } from '@/api/basic'
import { styleApi } from '@/api/style'
import { fileApi } from '@/api/system'
import { craftStandardApi, techPackApi } from '@/api/techpack'
import { useFileDrop } from '@/composables/useFileDrop'
import { useUploadScope } from '@/composables/usePendingUploads'
import { useUserStore } from '@/stores/user'
import type { FileVO } from '@/types/system'
import type {
  CraftImport,
  CraftSection,
  CraftStandard,
  PackFileForm,
  PackStatus,
} from '@/types/techpack'
import { formatDate } from '@/utils/format'
import { MAX_UPLOAD_SIZE } from '@/utils/request'
import { orNull } from '@/views/basic/common'
import { cloneData } from './bomTable'
import { applyImportToDraft, type CraftDraft } from './craftRuns'
import CraftImages from './CraftImages.vue'
import CraftSizeChart from './CraftSizeChart.vue'
import CraftStandardDialog from './CraftStandardDialog.vue'
import CraftTexts from './CraftTexts.vue'
import TechPackFiles from './TechPackFiles.vue'

/**
 * 资料包「工艺单」子页签（docs/api/01-资料包.md §4.3，RFC 033 §5）：
 * 1. 顶上一行：公司标准版本、上传工艺单 Excel、导出 Excel / PDF（含"带物料清单"勾选）、公司标准入口
 * 2. 认出来的：上传后展示识别说明、多表"换成这张"、尺码组不匹配时"款式换成…"/"用这些码建尺码组"、撤销这次导入、收起
 * 3. 尺寸表（独立拖放区收工艺单 Excel，不与工艺图/文件拖放区互相嵌套）
 * 4. 工艺图（CRAFT_IMAGE 组，自有拖放区）
 * 5. 工艺说明（独立拖放区收工艺单 Excel）
 * 6. 文件（TechPackFiles：导入的工艺单、纸样和其他、导入的 BOM 表，每组自有拖放区）
 */
const props = withDefaults(
  defineProps<{
    packId: string
    styleId: string
    sizes: string[]
    baseSize: string
    sizeGroupName?: string
    skuCount?: number
    status: PackStatus
    standardTime: string | null
    disabled?: boolean
    dirty?: boolean
    /** 检查是否存在尺寸表/本次导入以外的未保存修改（换尺码组前提示先保存） */
    hasOtherUnsaved?: () => boolean
    /** 保存整个资料包草稿；返回是否保存成功 */
    saveBeforeAction?: () => Promise<boolean>
    /** 换尺码组后重新加载款式和当前资料包详情 */
    reloadAfterSwitchSizeGroup?: () => Promise<void>
  }>(),
  {
    sizeGroupName: '',
    skuCount: undefined,
    disabled: false,
    dirty: false,
    hasOtherUnsaved: () => false,
    saveBeforeAction: async () => false,
    reloadAfterSwitchSizeGroup: async () => {},
  },
)

const craft = defineModel<CraftDraft>('craft', { required: true })
const files = defineModel<PackFileForm[]>('files', { required: true })

const user = useUserStore()
const uploads = useUploadScope()
let mounted = true
onBeforeUnmount(() => { mounted = false })

const sizeChartRef = ref<InstanceType<typeof CraftSizeChart>>()
const textsRef = ref<InstanceType<typeof CraftTexts>>()
const excelInputRef = ref<HTMLInputElement>()

// ---------- 公司标准（实时同步草稿显示 + 恢复成标准时取数） ----------
const standardVisible = ref(false)
const liveStandard = ref<Partial<Record<CraftSection, string>>>({})
const liveStandardTime = ref<string | null>(null)
let standardFetched = false

const effectiveStandardTime = computed(() => liveStandardTime.value ?? props.standardTime)
function formatStandardDate(iso: string): string {
  const d = formatDate(iso)
  const thisYear = String(new Date().getFullYear())
  return d.startsWith(`${thisYear}-`) ? d.slice(5) : d
}

function applyStandardMap(std: CraftStandard) {
  const map: Partial<Record<CraftSection, string>> = {}
  for (const t of std.texts ?? []) map[t.section] = t.content
  liveStandard.value = map
  liveStandardTime.value = std.updateTime
  standardFetched = true
}

function onStandardSaved(std: CraftStandard) {
  applyStandardMap(std)
}

async function loadStandard() {
  try {
    const std = await craftStandardApi.get()
    if (mounted) applyStandardMap(std)
  } catch {
    // 取不到：各段按"没有公司标准"显示，点"恢复成标准"时再取
  }
}

// 草稿要知道哪几段有公司标准：上传的字和标准不一样时标"本款改过"、能"恢复成标准"，没有标准的段标"本款填"
if (props.status === 'DRAFT') void loadStandard()

async function resolveStandard(section: CraftSection): Promise<string> {
  if (!standardFetched) await loadStandard()
  return liveStandard.value[section] ?? ''
}

// ---------- 上传工艺单 Excel & 认出来的一栏 ----------
const EXCEL_EXTS = ['xls', 'xlsx']
const extOf = (name: string) => name.slice(name.lastIndexOf('.') + 1).toLowerCase()

const importing = ref(false)
const importResult = ref<CraftImport | null>(null)
const notesCollapsed = ref(false)
let lastImportFile: File | null = null
let lastImportTable: number | null = null
let uploadedSheetCache: { file: File; vo: FileVO } | null = null
const undoSnapshot = ref<{ craft: CraftDraft; files: PackFileForm[] } | null>(null)
let importSeq = 0
let rowKeySeq = 0
const nextRowKey = () => `imp-${++rowKeySeq}`

const otherTables = computed(() => {
  const r = importResult.value
  if (!r || r.tables.length <= 1) return []
  return r.tables.filter((t) => t.index !== r.table)
})

function resetImportSession() {
  importSeq++
  importResult.value = null
  notesCollapsed.value = false
  lastImportFile = null
  lastImportTable = null
  uploadedSheetCache = null
  undoSnapshot.value = null
}

watch(() => props.packId, () => {
  resetImportSession()
})

function attachSheetFile(vo: FileVO) {
  // 同名文件不重复加入"导入的工艺单"组（01 §4.3）
  if (files.value.some((f) => f.category === 'CRAFT_SHEET' && f.name === vo.name)) return
  const next = [...files.value]
  const lastIdx = next.map((f) => f.category).lastIndexOf('CRAFT_SHEET')
  next.splice(lastIdx < 0 ? next.length : lastIdx + 1, 0, { category: 'CRAFT_SHEET', ...vo })
  files.value = next
}

async function uploadSheetInBackground(file: File, seq: number) {
  if (files.value.some((f) => f.category === 'CRAFT_SHEET' && f.name === file.name)) return
  if (uploadedSheetCache && uploadedSheetCache.file === file) {
    attachSheetFile(uploadedSheetCache.vo)
    return
  }
  const task = uploads.begin()
  let ok = false
  try {
    const vo = await fileApi.upload(file)
    if (!mounted || !task.current() || seq !== importSeq) return
    uploadedSheetCache = { file, vo }
    attachSheetFile(vo)
    ok = true
  } finally {
    task.finish(ok)
  }
}

async function importExcelFile(
  file: File,
  tableIndex: number | null = null,
  options: { switchTable?: boolean; reimportAfterSwitch?: boolean } = {},
) {
  if (props.disabled || importing.value) return
  if (!EXCEL_EXTS.includes(extOf(file.name))) {
    ElMessage.error(`只认 .xls 或 .xlsx 工艺单：${file.name}`)
    return
  }
  if (file.size > MAX_UPLOAD_SIZE) {
    ElMessage.error(`${file.name} 超过 ${MAX_UPLOAD_SIZE / 1024 / 1024}MB，传不了`)
    return
  }

  const seq = ++importSeq
  const baseline = options.switchTable && undoSnapshot.value
    ? cloneData(undoSnapshot.value.craft)
    : cloneData(craft.value)
  const snapshotBefore = options.switchTable && undoSnapshot.value
    ? undoSnapshot.value
    : { craft: cloneData(craft.value), files: cloneData(files.value) }

  importing.value = true
  try {
    const res = await techPackApi.craftImport(props.packId, file, tableIndex)
    if (!mounted || seq !== importSeq) return
    lastImportFile = file
    lastImportTable = res.table
    undoSnapshot.value = snapshotBefore
    craft.value = applyImportToDraft(baseline, res, nextRowKey)
    importResult.value = res
    notesCollapsed.value = false

    // 文件同时放进"导入的工艺单"组（同名不重复加）
    if (!options.switchTable || options.reimportAfterSwitch) {
      void uploadSheetInBackground(file, seq)
    }

    if (res.table != null) {
      ElMessage.success(`认出了 ${res.sizeChart.length} 个部位，核对后点「保存」生效`)
    } else {
      ElMessage.warning('没认出尺寸表，请看「认出来的」说明')
    }
  } finally {
    if (seq === importSeq) importing.value = false
  }
}

function onPickExcel(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (file) void importExcelFile(file)
}

function onDropExcel(dropped: File[]) {
  const excel = dropped.find((f) => EXCEL_EXTS.includes(extOf(f.name)))
  if (!excel) return
  if (dropped.length > 1) ElMessage.info(`一次认一份工艺单，正在认 ${excel.name}`)
  void importExcelFile(excel)
}

/** 尺寸表、工艺说明各自独立的拖放区（不套住工艺图和文件，免得外层遮罩盖住里层） */
const chartDrop = useFileDrop({
  accept: '.xls,.xlsx',
  disabled: () => props.disabled || importing.value,
  onFiles: onDropExcel,
})
const textsDrop = useFileDrop({
  accept: '.xls,.xlsx',
  disabled: () => props.disabled || importing.value,
  onFiles: onDropExcel,
})

function switchTable(tableIndex: number) {
  if (!lastImportFile) return
  void importExcelFile(lastImportFile, tableIndex, { switchTable: true })
}

function undoImport() {
  if (!undoSnapshot.value) return
  const snap = undoSnapshot.value
  resetImportSession()
  craft.value = cloneData(snap.craft)
  files.value = cloneData(snap.files)
  ElMessage.success('已撤销这次导入')
}

// ---------- 尺码组不匹配：换尺码组 / 建尺码组 ----------
const switchingGroup = ref(false)
const canSwitchByPerm = computed(() => user.hasPerm('style:style:edit') && user.hasPerm('style:style:remove'))

async function onSwitchSizeGroup(groupId: string, groupName: string) {
  if (switchingGroup.value) return
  if (props.hasOtherUnsaved()) {
    ElMessage.warning('页面上有尺寸表以外没保存的修改，请先点右上角「保存」再换尺码组')
    return
  }
  const skuText = props.skuCount != null ? `现有的 ${props.skuCount} 个 SKU` : '现有的全部 SKU'
  try {
    await ElMessageBox.confirm(
      `${skuText} 删掉，按新尺码组和现有的颜色重新生成；价格一样的照带，不一样的换完去颜色尺码补；物料清单按尺码填的，新码要补。`,
      `款式换成「${groupName}」`,
      {
        confirmButtonText: '换尺码组',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      },
    )
  } catch {
    return
  }

  const fileToReimport = lastImportFile
  const tableToReimport = lastImportTable
  const cachedSheet = uploadedSheetCache

  switchingGroup.value = true
  try {
    const newCount = await styleApi.switchSizeGroup(props.styleId, groupId)
    ElMessage.success(`已换成「${groupName}」，重新生成 ${newCount} 个 SKU`)
    await props.reloadAfterSwitchSizeGroup()
    if (fileToReimport) {
      uploadedSheetCache = cachedSheet
      await importExcelFile(fileToReimport, tableToReimport, { reimportAfterSwitch: true })
    }
  } finally {
    switchingGroup.value = false
  }
}

// 建尺码组小对话框（NO_GROUP 且 canCreate）
const createGroupVisible = ref(false)
const createGroupSaving = ref(false)
const createGroupRef = ref<FormInstance>()
const createGroupForm = reactive({ name: '', sizes: '', baseSize: '' })
const createGroupRules: FormRules = {
  name: [{ required: true, message: '请输入尺码组名称', trigger: 'blur' }],
  sizes: [{ required: true, message: '请输入尺码', trigger: 'blur' }],
}

function splitSizes(text: string): string[] {
  return [...new Set(text.split(/[\s,，、;；|｜]+/).map((s) => s.trim().toUpperCase()).filter(Boolean))]
}

const parsedGroupSizes = computed(() => splitSizes(createGroupForm.sizes))
const effectiveBaseSize = computed(
  () => orNull(createGroupForm.baseSize) ?? parsedGroupSizes.value[Math.floor((parsedGroupSizes.value.length - 1) / 2)] ?? '',
)

function openCreateGroup() {
  const sg = importResult.value?.sizeGroup
  if (!sg) return
  createGroupForm.name = ''
  createGroupForm.sizes = sg.sizes.join(' ')
  createGroupForm.baseSize = sg.baseSize ?? sg.sizes[Math.floor((sg.sizes.length - 1) / 2)] ?? ''
  createGroupVisible.value = true
}

async function submitCreateGroup() {
  if (createGroupSaving.value) return
  await createGroupRef.value?.validate()
  const name = createGroupForm.name.trim()
  createGroupSaving.value = true
  let newGroupId: string
  try {
    newGroupId = await sizeGroupApi.create({
      name,
      sizes: createGroupForm.sizes,
      baseSize: orNull(createGroupForm.baseSize),
    })
    createGroupVisible.value = false
    ElMessage.success(`已新建尺码组「${name}」`)
  } finally {
    createGroupSaving.value = false
  }
  // 建好接着换（有换尺码组权限的话）
  const sg = importResult.value?.sizeGroup
  if (sg?.canSwitch || canSwitchByPerm.value) {
    await onSwitchSizeGroup(newGroupId, name)
  } else {
    ElMessage.info(`尺码组「${name}」已建好，请有权限的人给款式换尺码组`)
  }
}

// ---------- 导出 Excel / PDF ----------
const pdfWithBom = ref(false)
const exportingExcel = ref(false)
const exportingPdf = ref(false)

async function ensureSavedForExport(): Promise<boolean> {
  if (!props.dirty) return true
  try {
    await ElMessageBox.confirm('导出按已保存的内容生成。有没保存的修改，先保存再导出？', '先保存再导出？', {
      confirmButtonText: '保存并导出',
      cancelButtonText: '直接导出上次保存的',
      distinguishCancelAndClose: true,
    })
    return await props.saveBeforeAction()
  } catch (action) {
    return action === 'cancel'
  }
}

async function onExport(kind: 'excel' | 'pdf') {
  if (kind === 'excel' ? exportingExcel.value : exportingPdf.value) return
  const go = await ensureSavedForExport()
  if (!go) return
  if (kind === 'excel') {
    exportingExcel.value = true
    try {
      await techPackApi.craftExcel(props.packId)
    } finally {
      exportingExcel.value = false
    }
  } else {
    exportingPdf.value = true
    try {
      await techPackApi.craftPdf(props.packId, pdfWithBom.value)
    } finally {
      exportingPdf.value = false
    }
  }
}

defineExpose({
  focusSizeChart: (size: string | null) => sizeChartRef.value?.focusSize(size),
  focusSection: (section: CraftSection) => textsRef.value?.focusSection(section),
  resetImportSession,
})
</script>

<template>
  <div class="craft-tab">
    <!-- 1. 顶上一行 -->
    <div class="craft-top">
      <span class="dim std-info">
        <template v-if="effectiveStandardTime">按公司标准 {{ formatStandardDate(effectiveStandardTime) }} 版</template>
        <template v-else>还没设公司标准</template>
      </span>

      <div class="top-acts">
        <template v-if="!disabled">
          <el-button type="primary" size="small" icon="Upload" :loading="importing" @click="excelInputRef?.click()">
            上传工艺单 Excel
          </el-button>
          <input ref="excelInputRef" type="file" accept=".xls,.xlsx" hidden @change="onPickExcel" />
        </template>
        <el-button size="small" icon="Download" :loading="exportingExcel" @click="onExport('excel')">导出 Excel</el-button>
        <el-dropdown split-button size="small" :disabled="exportingPdf" :hide-on-click="false" @click="onExport('pdf')">
          <span>{{ exportingPdf ? '导出中…' : '导出 PDF' }}</span>
          <template #dropdown>
            <el-dropdown-menu>
              <div class="pdf-opt-row" @click.stop>
                <el-checkbox v-model="pdfWithBom" size="small">带物料清单（不带价格）</el-checkbox>
              </div>
              <el-dropdown-item divided @click="onExport('pdf')">
                导出 PDF{{ pdfWithBom ? '（带物料清单）' : '' }}
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button size="small" @click="standardVisible = true">公司标准</el-button>
      </div>
    </div>

    <!-- 2. 认出来的（上传工艺单 Excel 后出现） -->
    <section v-if="importResult" class="import-card">
      <div class="import-head">
        <strong>认出来的</strong>
        <span class="dim fname" :title="importResult.fileName">{{ importResult.fileName }}</span>
        <span class="gap" />
        <el-button v-if="undoSnapshot" link size="small" @click="undoImport">撤销这次导入</el-button>
        <el-button link size="small" @click="notesCollapsed = !notesCollapsed">{{ notesCollapsed ? '展开' : '收起' }}</el-button>
      </div>

      <div v-if="!notesCollapsed" class="import-body">
        <ul class="import-notes">
          <li v-for="(n, i) in importResult.notes" :key="i" :class="n.level">{{ n.text }}</li>
          <li v-for="t in otherTables" :key="`tbl-${t.index}`" class="info">
            还有一张：{{ t.where }}<template v-if="t.code">（{{ t.code }}）</template>
            <button type="button" class="link-btn" :disabled="importing" @click="switchTable(t.index)">换成这张</button>
          </li>
        </ul>

        <!-- 尺码组不匹配操作 -->
        <div v-if="importResult.sizeGroup.status === 'OTHER_GROUP'" class="sg-act">
          <el-button
            v-if="importResult.sizeGroup.canSwitch && importResult.sizeGroup.groupId && importResult.sizeGroup.groupName"
            type="primary"
            plain
            size="small"
            :loading="switchingGroup"
            @click="onSwitchSizeGroup(importResult.sizeGroup.groupId, importResult.sizeGroup.groupName)"
          >
            款式换成「{{ importResult.sizeGroup.groupName }}」
          </el-button>
          <span v-else class="warn-txt small">
            给款式换尺码组要款式的编辑和删除权限，请有权限的人换；不在尺码组里的码保存时不存
          </span>
        </div>

        <div v-else-if="importResult.sizeGroup.status === 'NO_GROUP'" class="sg-act">
          <el-button
            v-if="importResult.sizeGroup.canCreate"
            type="primary"
            plain
            size="small"
            :loading="switchingGroup"
            @click="openCreateGroup"
          >
            用这些码建尺码组
          </el-button>
          <span v-else class="warn-txt small">
            请有权限的人建尺码组：码是 {{ importResult.sizeGroup.sizes.join('、') }}
          </span>
        </div>
      </div>
    </section>

    <!-- 3. 尺寸表（独立拖放区，不套住下面的工艺图和文件） -->
    <div class="craft-drop-zone" :class="{ dragging: chartDrop.dragging.value }" v-on="chartDrop.listeners">
      <CraftSizeChart
        ref="sizeChartRef"
        v-model="craft.sizeChart"
        :pack-id="packId"
        :sizes="sizes"
        :base-size="baseSize"
        :size-group-name="sizeGroupName"
        :extra-sizes="craft.extraSizes"
        :disabled="disabled"
      />
      <div v-if="chartDrop.dragging.value" class="drop-mask">松开就认这份工艺单</div>
    </div>

    <!-- 4. 工艺图（CRAFT_IMAGE 组，自有拖放区） -->
    <CraftImages v-model="files" :disabled="disabled" />

    <!-- 5. 工艺说明（独立拖放区，不套住其他块） -->
    <div class="craft-drop-zone" :class="{ dragging: textsDrop.dragging.value }" v-on="textsDrop.listeners">
      <CraftTexts
        ref="textsRef"
        v-model:texts="craft.texts"
        v-model:packing-mode="craft.packingMode"
        :disabled="disabled"
        :is-draft="status === 'DRAFT'"
        :live-standard="liveStandard"
        :resolve-standard="resolveStandard"
      />
      <div v-if="textsDrop.dragging.value" class="drop-mask">松开就认这份工艺单</div>
    </div>

    <!-- 6. 文件（导入的工艺单、纸样和其他、导入的 BOM 表，各组自有拖放区） -->
    <TechPackFiles v-model="files" :pack-id="packId" :disabled="disabled" />

    <!-- 公司标准对话框 -->
    <CraftStandardDialog v-model="standardVisible" @saved="onStandardSaved" />

    <!-- 用这些码建尺码组对话框 -->
    <el-dialog v-model="createGroupVisible" title="用这些码建尺码组" width="min(520px, 94vw)" append-to-body>
      <el-form ref="createGroupRef" class="form-grid" :model="createGroupForm" :rules="createGroupRules" label-position="top">
        <el-form-item label="名称" prop="name">
          <el-input v-model="createGroupForm.name" maxlength="50" placeholder="如 号型 15 码" />
        </el-form-item>
        <el-form-item label="基码">
          <el-select v-model="createGroupForm.baseSize" filterable clearable :placeholder="effectiveBaseSize ? `默认 ${effectiveBaseSize}` : '不填取中间那个'" style="width: 100%">
            <el-option v-for="s in parsedGroupSizes" :key="s" :label="s" :value="s" />
          </el-select>
        </el-form-item>
        <el-form-item label="尺码" prop="sizes" class="full">
          <el-input v-model="createGroupForm.sizes" class="code" placeholder="按顺序，空格隔开" />
        </el-form-item>
      </el-form>
      <p class="dim small">建好以后只能往后追加尺码，不能删、改、调顺序，基码不能换。</p>
      <template #footer>
        <span class="preview dim code">{{ parsedGroupSizes.length ? `${parsedGroupSizes.length} 个码，基码 ${effectiveBaseSize}` : '' }}</span>
        <el-button @click="createGroupVisible = false">取消</el-button>
        <el-button type="primary" :loading="createGroupSaving" @click="submitCreateGroup">
          {{ canSwitchByPerm ? '建尺码组并换给本款' : '新增尺码组' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.craft-tab {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.craft-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
}

.std-info {
  font-size: 12.5px;
}

.top-acts {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.top-acts :deep(.el-button + .el-button) {
  margin-left: 0;
}

.pdf-opt-row {
  padding: 6px 12px;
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

.gap {
  flex: 1;
}

.import-body {
  margin-top: 8px;
  padding-top: 8px;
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

.sg-act {
  margin-top: 10px;
}

.craft-drop-zone {
  position: relative;
}

.link-btn {
  padding: 0;
  margin-left: 6px;
  font: inherit;
  color: var(--lm-accent);
  cursor: pointer;
  background: none;
  border: 0;
}

.link-btn:hover {
  text-decoration: underline;
}

.warn-txt {
  color: var(--lm-pending-text);
}

.small {
  font-size: 12px;
}

.preview {
  margin-right: auto;
  font-size: 12px;
}
</style>
