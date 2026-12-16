<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { fileApi } from '@/api/system'
import { techPackApi } from '@/api/techpack'
import DataPick, { type PickedRows } from '@/components/DataPick.vue'
import RecognizeDialog from '@/components/RecognizeDialog.vue'
import StatusTag from '@/components/StatusTag.vue'
import { useUploadScope } from '@/composables/usePendingUploads'
import { useFileDrop } from '@/composables/useFileDrop'
import type { MaterialGroupPickRow } from '@/types/basic'
import type { OcrTask } from '@/types/ocr'
import type { FileVO } from '@/types/system'
import { BOM_IMPORT_STATUS, BOM_SKU_MODE, type BomImport, type BomImportRow } from '@/types/techpack'
import { MAX_UPLOAD_SIZE } from '@/utils/request'
import { BOM_OWNER_SHORT, useBomOwner } from './bomOwner'
import BomPartSelect from './BomPartSelect.vue'

/** 加进物料清单的东西：行（和 bomItems 一个样子，没有 id）、替换还是接在后面、加工费、运费、导入的文件（挂到工艺单页签） */
export interface BomImportApply {
  items: NonNullable<BomImportRow['item']>[]
  mode: 'replace' | 'append'
  laborPrice: number | null
  /** 鞋类 BOM 的加工费是几块合起来的：各块的数 */
  laborNote: string | null
  fees: { name: string; amount: number }[]
  /** 导入的原件：Excel 一个，识别的是照片、PDF 几个（挂到工艺单页签"导入的 BOM 表"组） */
  files: FileVO[]
}

/**
 * 从甲方的 BOM 表导入物料清单（docs/api/01 §3.12、§4.5，RFC 011 §4.3，原型 TpImport）。
 * 选文件 → 后端认（只解析不写库）→ 预览表上改部位、用量、损耗、单价，没认出来的挑物料或者不导 → 加进物料清单。
 * 没有 Excel 只有照片、PDF 的（RFC 023 §3）：recognizable 时多一个"传照片、PDF"，识别成表、人核对过，
 * 后端把这张表当 Excel 认（bom-import-table），后面一样；原件加进物料清单时一起挂到工艺单页签。
 * 不在这里新建物料（甲方 11-18 答 Q49：BOM 导入只认不建，新物料先到物料库建）。
 * 加进去以后只是改了资料包页面上的表单，和手填一样，点"保存"才存。
 * Excel 也能直接拖到对话框里（RFC 024 §4）。
 *
 *   <BomImportDialog ref="importer" :pack-id="detail.id" :existing="draft.bomItems.length" :can-see-cost="canSeeCost" @apply="onImport" />
 *   importer.value?.open()
 *
 * 挑了物料、换了 sheet 都带着原文件重新调一次；已经改过的行物料没变就留着改过的。
 * 只能填一块的人（RFC 012 §3.2）：另一块的行标"归生产填，不导"，挑物料也只列自己那块的类型；existing 只算自己那块的行
 */
const props = defineProps<{ packId: string; existing: number; canSeeCost: boolean; recognizable?: boolean }>()
const emit = defineEmits<{ apply: [payload: BomImportApply] }>()

const uploads = useUploadScope()
const { ownerOf, canFill, pickParams } = useBomOwner()
/** 认出来了、但归另一块填的行：不导 */
function othersRow(r: BomImportRow): string | null {
  if (!r.item) return null
  const owner = ownerOf(r.item.materialType)
  return canFill(owner) ? null : `归${BOM_OWNER_SHORT[owner]}填，不导`
}

const visible = ref(false)
const loading = ref(false)
const applying = ref(false)
const file = ref<File | null>(null)
const result = ref<BomImport | null>(null)
const rows = ref<BomImportRow[]>([])
const sheet = ref<number | null>(null)
const picks = ref<Record<number, string>>({})
const skipped = ref<Set<number>>(new Set())
const fileInput = ref<HTMLInputElement>()
/** 识别来的表：挑了物料要带着这张表重新认 */
const table = ref<{ taskId: string; rows: string[][]; files: FileVO[] } | null>(null)
const recognizeVisible = ref(false)

function open() {
  file.value = null
  table.value = null
  result.value = null
  rows.value = []
  sheet.value = null
  picks.value = {}
  skipped.value = new Set()
  visible.value = true
}
defineExpose({ open })

function chooseFile() {
  fileInput.value?.click()
}

async function onFile(event: Event) {
  const input = event.target as HTMLInputElement
  const picked = input.files?.[0]
  input.value = ''
  if (picked) await takeFile(picked)
}

/** 拖进来的 Excel（RFC 024 §4）：一次认一张表，拖了几个只用第一个 */
const drop = useFileDrop({
  disabled: () => loading.value,
  onFiles: (files) => {
    if (files.length > 1) ElMessage.warning(`一次认一张表，用的是 ${files[0]!.name}`)
    void takeFile(files[0]!)
  },
})

async function takeFile(picked: File) {
  if (!/\.(xls|xlsx)$/i.test(picked.name)) {
    ElMessage.error('只收 .xls、.xlsx 的 Excel 文件')
    return
  }
  if (picked.size > MAX_UPLOAD_SIZE) {
    ElMessage.error(`${picked.name} 太大，Excel 最大 10MB`)
    return
  }
  file.value = picked
  table.value = null
  sheet.value = null
  picks.value = {}
  skipped.value = new Set()
  rows.value = []
  await parse(false)
}

/** 调后端认一次。keep = 同一张 sheet 重新认（挑了、建了物料）：改过的行物料没变就留着改过的 */
async function parse(keep: boolean) {
  const t = table.value
  if (!file.value && !t) return
  loading.value = true
  try {
    const next = t
      ? await techPackApi.bomImportTable(props.packId, t.taskId, t.rows, picks.value)
      : await techPackApi.bomImport(props.packId, file.value!, sheet.value, picks.value)
    show(next, keep)
  } catch {
    // 认不出这张表、不是草稿了：消息 request.ts 弹过了，什么都不改
    if (!keep) file.value = null
  } finally {
    loading.value = false
  }
}

/** 认出来的结果放进预览表。keep：改过的行物料没变就留着改过的 */
function show(next: BomImport, keep: boolean) {
  const old = keep ? new Map(rows.value.map((r) => [r.line, r])) : new Map<number, BomImportRow>()
  rows.value = next.rows.map((r) => {
    const prev = old.get(r.line)
    return prev?.item && r.item && prev.item.materialId === r.item.materialId ? { ...r, item: prev.item } : r
  })
  result.value = next
  sheet.value = next.sheet
}

// ---------- 照片、PDF：识别成表，核对完当 Excel 认（RFC 023 §3） ----------
const recognizeFiles = (files: FileVO[]) => techPackApi.bomRecognize(props.packId, files)
const importTable = (taskId: string, rows: string[][]) => techPackApi.bomImportTable(props.packId, taskId, rows)
function onRecognized(next: BomImport, task: OcrTask, checked: string[][]) {
  file.value = null
  table.value = { taskId: task.id, rows: checked, files: task.files.map((f) => ({ url: f.url, name: f.name, size: f.size ?? 0, thumbUrl: null })) }
  picks.value = {}
  skipped.value = new Set()
  show(next, false)
}

async function onSheetChange() {
  picks.value = {}
  skipped.value = new Set()
  await parse(false)
}

const sheetOptions = computed(() => (result.value?.sheets ?? []).map((s) => ({
  value: s.index,
  label: s.title ? `${s.name}：${s.title}` : s.name,
  disabled: !s.bom,
})))

// ---------- 没认出来的行：挑物料、不导 ----------
const pickingLine = ref<number | null>(null)
const picking = ref(false)
function startPick(line: number) {
  pickingLine.value = line
  picking.value = true
}
async function onPicked(picked: PickedRows) {
  const row = (picked as MaterialGroupPickRow[])[0]
  if (!row || pickingLine.value == null) return
  picks.value = { ...picks.value, [pickingLine.value]: row.materialId }
  await parse(true)
}

function toggleSkip(line: number) {
  const next = new Set(skipped.value)
  if (next.has(line)) next.delete(line)
  else next.add(line)
  skipped.value = next
}

// ---------- 加进物料清单 ----------
const importable = computed(() => rows.value.filter((r) => !skipped.value.has(r.line) && r.item && !othersRow(r)))
const others = computed(() => rows.value.filter((r) => !skipped.value.has(r.line) && othersRow(r)).length)
const blocked = computed(() => rows.value.filter((r) => !skipped.value.has(r.line) && !r.item).length)

async function apply() {
  if (!importable.value.length || blocked.value) return
  let mode: BomImportApply['mode'] = 'append'
  if (props.existing > 0) {
    try {
      await ElMessageBox.confirm(`物料清单里已经有 ${props.existing} 行。`, '加进物料清单', {
        confirmButtonText: `替换现有 ${props.existing} 行`,
        cancelButtonText: '加在后面',
        distinguishCancelAndClose: true,
      })
      mode = 'replace'
    } catch (action) {
      if (action !== 'cancel') return
    }
  }
  applying.value = true
  // 导入的表留一份在工艺单页签上；传不上去也照样加行。识别的原件已经传过了
  let saved: FileVO[] = table.value?.files ?? []
  if (file.value) {
    const task = uploads.begin()
    try {
      saved = [await fileApi.upload(file.value)]
    } catch {
      ElMessage.warning('BOM 表没传上去，物料清单照样加了；要留底的话在工艺单页签上自己传一份')
    } finally {
      task.finish(saved.length > 0)
    }
  }
  applying.value = false
  emit('apply', {
    items: importable.value.map((r) => r.item!),
    mode,
    laborPrice: props.canSeeCost ? (result.value?.laborPrice ?? null) : null,
    laborNote: props.canSeeCost ? (result.value?.laborNote ?? null) : null,
    fees: props.canSeeCost ? (result.value?.fees ?? []) : [],
    files: saved,
  })
  visible.value = false
}

function sourceText(r: BomImportRow) {
  const s = r.source
  return [s.name, s.spec, s.color].filter((t) => t && t !== '/').join(' · ')
}
function skuText(item: NonNullable<BomImportRow['item']>) {
  if (item.skuMode === 'FIXED') return item.skus[0] ? item.skus[0].skuCode : '没配料'
  return `${BOM_SKU_MODE[item.skuMode]} · ${item.skus.length} 个 SKU`
}
</script>

<template>
  <el-dialog v-model="visible" title="从 BOM 表导入物料清单" width="min(1180px, 96vw)" top="4vh" append-to-body>
    <input ref="fileInput" type="file" accept=".xls,.xlsx" hidden @change="onFile" />
    <div v-loading="loading" class="body" :class="{ dragging: drop.dragging.value }" v-on="drop.listeners">
      <div class="toolbar">
        <el-button :type="file || table ? 'default' : 'primary'" icon="Upload" @click="chooseFile">{{ file ? '换一个文件' : '选 BOM 表（Excel）' }}</el-button>
        <el-button v-if="recognizable" icon="Camera" @click="recognizeVisible = true">{{ table ? '重新传照片、PDF' : '传照片、PDF' }}</el-button>
        <span v-if="file" class="dim name">{{ file.name }}</span>
        <span v-else-if="table" class="dim name">识别的表（{{ table.files.length }} 个文件）</span>
        <template v-if="result && result.sheets.length > 1">
          <span class="dim">用哪张表</span>
          <el-select v-model="sheet" filterable class="sheet-sel" @change="onSheetChange">
            <el-option v-for="o in sheetOptions" :key="o.value" :label="o.disabled ? `${o.label}（不是 BOM 表）` : o.label" :value="o.value" :disabled="o.disabled" />
          </el-select>
        </template>
      </div>

      <p v-if="!file && !table" class="dim hint">
        选甲方的 BOM 明细表（.xls、.xlsx），也可以直接拖进来。系统按表头认列、按名称和规格对物料库，认不出的当场挑；导不了的照常手工填。<template v-if="recognizable">只有纸质的、PDF 的，点「传照片、PDF」先识别成表。</template>
      </p>

      <el-table v-else-if="result" :data="rows" row-key="line" scrollbar-always-on max-height="58vh" empty-text="这张表上没有物料行"
        :row-class-name="({ row }: { row: BomImportRow }) => (skipped.has(row.line) ? 'skipped' : '')">
        <el-table-column label="行" width="52" class-name="num" fixed="left">
          <template #default="{ row }">{{ row.line }}</template>
        </el-table-column>
        <el-table-column label="表里写的" min-width="200">
          <template #default="{ row }">
            {{ sourceText(row as BomImportRow) }}
            <div class="dim small">{{ [row.source.usage, row.source.unit].filter(Boolean).join(' ') }}<template v-if="row.source.price"> · ¥{{ row.source.price }}</template></div>
          </template>
        </el-table-column>
        <el-table-column label="认成" width="200">
          <template #default="{ row }">
            <template v-if="row.item">
              <span class="code">{{ row.item.materialCode }}</span> {{ row.item.materialName }}
              <div class="dim small">{{ skuText(row.item) }}</div>
            </template>
            <span v-else class="dim">—</span>
          </template>
        </el-table-column>
        <el-table-column label="部位" width="120">
          <template #default="{ row }">
            <BomPartSelect v-if="row.item" v-model="row.item.part" size="small" placeholder="选或输入部位" :class="{ missing: !row.item.part }" />
          </template>
        </el-table-column>
        <el-table-column label="用量" width="104" class-name="num" align="right">
          <template #default="{ row }">
            <el-input-number v-if="row.item" v-model="row.item.usageQty" size="small" :min="0" :precision="4" :controls="false" />
          </template>
        </el-table-column>
        <el-table-column label="损耗 %" width="84" class-name="num" align="right">
          <template #default="{ row }">
            <el-input-number v-if="row.item" v-model="row.item.lossPct" size="small" :min="0" :precision="2" :controls="false" />
          </template>
        </el-table-column>
        <el-table-column v-if="canSeeCost" label="单价" width="104" class-name="num" align="right">
          <template #default="{ row }">
            <el-input-number v-if="row.item" v-model="row.item.refPrice" size="small" :min="0" :precision="4" :controls="false" />
          </template>
        </el-table-column>
        <el-table-column label="状态" width="96">
          <template #default="{ row }">
            <StatusTag v-if="skipped.has(row.line)" tone="off">不导</StatusTag>
            <StatusTag v-else-if="othersRow(row as BomImportRow)" tone="off" :title="othersRow(row as BomImportRow)!">{{ othersRow(row as BomImportRow) }}</StatusTag>
            <StatusTag v-else :tone="BOM_IMPORT_STATUS[(row as BomImportRow).status].tone">{{ BOM_IMPORT_STATUS[(row as BomImportRow).status].label }}</StatusTag>
          </template>
        </el-table-column>
        <el-table-column label="提示" width="220" :show-overflow-tooltip="false">
          <template #default="{ row }">
            <div v-for="n in row.notes" :key="n" class="note">{{ n }}</div>
          </template>
        </el-table-column>
        <el-table-column label="" width="116" align="right" fixed="right">
          <template #default="{ row }">
            <el-button v-if="!row.item && !skipped.has(row.line)" link type="primary" size="small" @click="startPick(row.line)">挑物料</el-button>
            <el-button link size="small" @click="toggleSkip(row.line)">{{ skipped.has(row.line) ? '要导' : '不导' }}</el-button>
          </template>
        </el-table-column>
      </el-table>

      <p v-if="result && canSeeCost && (result.laborPrice != null || result.fees.length)" class="dim extra">
        一起带进核价：<span v-if="result.laborPrice != null" class="fee">加工费 ¥{{ result.laborPrice }}<template v-if="result.laborNote">（{{ result.laborNote }}）</template></span>
        <span v-for="f in result.fees" :key="f.name" class="fee">{{ f.name }} ¥{{ f.amount }}</span>
      </p>
      <div v-if="drop.dragging.value" class="drop-mask">松开就认这张 BOM 表（.xls、.xlsx）</div>
    </div>

    <template #footer>
      <span v-if="blocked" class="warn-txt">还有 {{ blocked }} 行没认出来：挑物料或者点「不导」；物料库里没有的先到物料库建</span>
      <span v-else-if="others" class="dim">另有 {{ others }} 行归别人填，不导</span>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :disabled="!importable.length || blocked > 0" :loading="applying" @click="apply">加进物料清单（{{ importable.length }} 行）</el-button>
    </template>

    <DataPick v-model="picking" kind="material" single :params="pickParams" @pick="onPicked" />
    <RecognizeDialog v-if="recognizable" v-model="recognizeVisible" :draft-identity="`pack:${props.packId}`" title="识别 BOM 表" submit-text="用这个表导入"
      hint="拍清楚、拍全，几页一起传（按页的顺序）。会发给管理员配的模型服务，一页大概十几秒"
      check-hint="对着原件改，第一行是表头。面料、辅料、费用几块都留着，和 Excel 一样认"
      :recognize="recognizeFiles" :submit="importTable" @done="onRecognized" />
  </el-dialog>
</template>

<style scoped>
.body {
  position: relative;
  min-height: 160px;
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
  font-size: 12.5px;
}

.name {
  max-width: 320px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sheet-sel {
  width: 280px;
}

.hint,
.extra {
  margin: 8px 0 0;
  font-size: 12.5px;
}

.small {
  font-size: 11.5px;
}

.fee + .fee {
  margin-left: 12px;
}

.note {
  font-size: 12px;
  line-height: 1.4;
  color: var(--lm-pending-text);
}

.warn-txt {
  margin-right: 12px;
  font-size: 12.5px;
  color: var(--lm-pending-text);
}

.missing :deep(.el-select__wrapper) {
  box-shadow: 0 0 0 1px var(--lm-pending-text) inset;
}

:deep(.skipped) {
  color: var(--lm-faint);
}

.body :deep(.el-input-number) {
  width: 100%;
}
</style>
