<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules, type UploadFile, type UploadInstance, type UploadRawFile } from 'element-plus'
import { contractTemplateApi } from '@/api/contract'
import ExcelPreviewDialog from '@/components/ExcelPreviewDialog.vue'
import StatusTag from '@/components/StatusTag.vue'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { useUserStore } from '@/stores/user'
import { CONTRACT_KIND, type ContractKind, type Placeholder, type TemplateRow, type TemplateVersion } from '@/types/contract'
import type { ExcelBook } from '@/types/techpack'
import { formatDateTime } from '@/utils/format'

/**
 * 合同模板（RFC 020 §2、PRD §6.11.1）：甲方自己的 Excel 合同，要系统填的地方写占位符。
 * 导入出 V1；「更新」传新文件出新版本，旧版本停用但能看能下载；停用后生成合同时选不到；没出过合同的能删。
 * 下面列出全部能用的占位符
 */
const user = useUserStore()
/** 占位符的写法 {{名字}}（模板里直接写 {{ 会被当成插值） */
const ph = (name: string) => '{' + '{' + name + '}' + '}'
const canEdit = computed(() => user.hasPerm('contract:template:edit'))

const rows = ref<TemplateRow[]>([])
const loading = ref(false)
const placeholders = ref<Placeholder[]>([])

async function load() {
  loading.value = true
  try {
    rows.value = await contractTemplateApi.list()
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  void load()
  placeholders.value = await contractTemplateApi.placeholders()
})

/** 占位符按类别分组，模板页下面的那张表 */
const groups = computed(() => {
  const map = new Map<string, Placeholder[]>()
  for (const p of placeholders.value) map.set(p.group, [...(map.get(p.group) ?? []), p])
  return [...map.entries()].map(([group, items]) => ({ group, items }))
})

// ---------- 看 ----------
const previewing = ref(false)
const previewTitle = ref('')
const previewUrl = ref<string | undefined>()
let previewVersion = ''
const loadPreview = (): Promise<ExcelBook> => contractTemplateApi.excel(previewVersion)
function view(versionId: string, title: string, url: string | null) {
  previewVersion = versionId
  previewTitle.value = title
  previewUrl.value = url ?? undefined
  previewing.value = true
}

// ---------- 版本 ----------
const versionsOf = ref<TemplateRow | null>(null)
const versions = ref<TemplateVersion[]>([])
async function openVersions(row: TemplateRow) {
  versionsOf.value = row
  versions.value = await contractTemplateApi.versions(row.id)
}

// ---------- 导入、更新 ----------
const visible = ref(false)
const updating = ref<TemplateRow | null>(null)
const formRef = ref<FormInstance>()
const uploadRef = ref<UploadInstance>()
const form = reactive({ kind: 'PURCHASE' as ContractKind, name: '', remark: '', file: null as File | null })
const guard = useUnsavedChanges(form, visible)
const saving = ref(false)
const rules: FormRules = {
  name: [{ required: true, message: '请填模板名称', trigger: 'blur' }],
  file: [{ required: true, message: '请选 .xlsx 文件', trigger: 'change' }],
}

watch(visible, (on) => {
  if (!on) uploadRef.value?.clearFiles()
})

function openImport() {
  updating.value = null
  Object.assign(form, { kind: 'PURCHASE', name: '', remark: '', file: null })
  uploadRef.value?.clearFiles()
  formRef.value?.clearValidate()
  visible.value = true
}

function openUpdate(row: TemplateRow) {
  updating.value = row
  Object.assign(form, { kind: row.kind, name: row.name, remark: '', file: null })
  uploadRef.value?.clearFiles()
  formRef.value?.clearValidate()
  visible.value = true
}

function onFile(file: UploadFile) {
  form.file = file.raw ?? null
  void formRef.value?.validateField('file')
}

function onExceed(files: File[]) {
  uploadRef.value?.clearFiles()
  const raw = files[0] as UploadRawFile | undefined
  if (raw) uploadRef.value?.handleStart(raw)
}

async function save() {
  if (!(await formRef.value?.validate().catch(() => false))) return
  saving.value = true
  try {
    if (updating.value) {
      const r = await contractTemplateApi.newVersion(updating.value.id, form.file!, form.remark.trim() || undefined)
      ElMessage.success(`「${updating.value.name}」更新成 V${r.versionNo}，以前生成的合同不变`)
    } else {
      await contractTemplateApi.create(form.file!, { kind: form.kind, name: form.name.trim(), remark: form.remark.trim() || undefined })
      ElMessage.success(`导入了「${form.name.trim()}」V1`)
    }
    guard.markSaved()
    visible.value = false
    void load()
  } finally {
    saving.value = false
  }
}

// ---------- 停用、启用、删除 ----------
async function toggle(row: TemplateRow) {
  if (row.status === 1) {
    await ElMessageBox.confirm(`停用后生成合同时选不到「${row.name}」；已经用它出的合同不受影响。`, '停用模板', {
      confirmButtonText: '停用', type: 'warning',
    })
    await contractTemplateApi.disable(row.id)
  } else {
    await contractTemplateApi.enable(row.id)
  }
  void load()
}

async function remove(row: TemplateRow) {
  await ElMessageBox.confirm(`「${row.name}」和它的所有版本都会删掉，删了找不回来。`, '删除模板', { confirmButtonText: '删除', type: 'warning' })
  await contractTemplateApi.remove(row.id)
  ElMessage.success('删除了')
  void load()
}

defineExpose({ openImport, reload: load })
</script>

<template>
  <div>
    <el-table v-loading="loading" :data="rows" row-key="id" scrollbar-always-on empty-text="还没有模板：点右上角「导入模板」，传一份写好占位符的 Excel 合同">
      <el-table-column label="名称" prop="name" min-width="160" fixed="left" />
      <el-table-column label="类型" width="96">
        <template #default="{ row }">{{ CONTRACT_KIND[(row as TemplateRow).kind] }}</template>
      </el-table-column>
      <el-table-column label="版本" width="64" class-name="num">
        <template #default="{ row }">{{ (row as TemplateRow).versionNo ? `V${(row as TemplateRow).versionNo}` : '—' }}</template>
      </el-table-column>
      <el-table-column label="文件" prop="fileName" min-width="160" class-name="code" />
      <el-table-column label="上传" width="190">
        <template #default="{ row }">{{ (row as TemplateRow).uploadByName ?? '—' }} <span class="dim small">{{ formatDateTime((row as TemplateRow).uploadTime) }}</span></template>
      </el-table-column>
      <el-table-column label="出过" width="76" class-name="num" align="right">
        <template #default="{ row }">{{ (row as TemplateRow).usedCount ? `${(row as TemplateRow).usedCount} 份` : '—' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <StatusTag :tone="(row as TemplateRow).status === 1 ? 'active' : 'off'">{{ (row as TemplateRow).status === 1 ? '启用' : '停用' }}</StatusTag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="280" fixed="right" :show-overflow-tooltip="false">
        <template #default="{ row }">
          <el-button v-if="(row as TemplateRow).versionId" link type="primary"
            @click="view((row as TemplateRow).versionId!, `${(row as TemplateRow).name} V${(row as TemplateRow).versionNo}`, (row as TemplateRow).fileUrl)">看</el-button>
          <el-button link @click="openVersions(row as TemplateRow)">版本</el-button>
          <template v-if="canEdit">
            <el-button link @click="openUpdate(row as TemplateRow)">更新</el-button>
            <el-button link @click="toggle(row as TemplateRow)">{{ (row as TemplateRow).status === 1 ? '停用' : '启用' }}</el-button>
            <el-button v-if="!(row as TemplateRow).usedCount" link type="danger" @click="remove(row as TemplateRow)">删除</el-button>
          </template>
        </template>
      </el-table-column>
    </el-table>

    <section class="vars">
      <h4>能用的占位符</h4>
      <p class="dim small">在 Excel 合同里把要系统填的地方写成 <span class="code">{{ ph('乙方') }}</span> 这样（一个格子里可以有几个，也可以夹在字中间）。
        <span class="code">{{ ph('明细') }}</span> 单独占一格，写在明细表左上角，生成时往下展开，下面的内容跟着往下挪。写错的、这种合同用不了的，上传时会列出来。</p>
      <el-table :data="groups" row-key="group" :show-overflow-tooltip="false">
        <el-table-column label="类别" prop="group" width="190" />
        <el-table-column label="占位符">
          <template #default="{ row }">
            <div v-for="p in (row as { items: Placeholder[] }).items" :key="p.name" class="var">
              <span class="code">{{ ph(p.name) }}</span><span v-if="p.note" class="dim"> {{ p.note }}</span>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </section>

    <el-dialog v-model="visible" :title="updating ? `更新模板：${updating.name}` : '导入合同模板'" width="min(560px, 94vw)" :before-close="guard.beforeClose">
      <el-form ref="formRef" class="form-grid" :model="form" :rules="rules" label-position="top">
        <el-form-item label="适用单据">
          <el-segmented v-model="form.kind" :disabled="!!updating"
            :options="[{ label: '采购合同（采购单）', value: 'PURCHASE' }, { label: '加工合同（外发加工单、成品采购单）', value: 'PRODUCTION' }]" />
        </el-form-item>
        <el-form-item label="名称" prop="name" class="full">
          <el-input v-model="form.name" :disabled="!!updating" maxlength="100" placeholder="如：物料采购合同" />
        </el-form-item>
        <el-form-item label="Excel 文件（.xlsx）" prop="file" class="full">
          <el-upload ref="uploadRef" drag :auto-upload="false" :limit="1" accept=".xlsx" :show-file-list="true" :on-change="onFile" :on-exceed="onExceed" :on-remove="() => (form.file = null)">
            <div class="dim">把写好占位符的 Excel 拖到这里，或点一下选文件</div>
          </el-upload>
        </el-form-item>
        <el-form-item :label="updating ? '这次改了什么' : '备注'" class="full">
          <el-input v-model="form.remark" maxlength="255" :placeholder="updating ? '如：违约金改成每日 0.5%' : '选填'" />
        </el-form-item>
      </el-form>
      <div v-if="updating" class="dim small">更新后 V{{ updating.versionNo }} 自动停用（还能看、能下载）；已经生成的合同正文不变。</div>
      <template #footer>
        <el-button @click="visible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">{{ updating ? '上传新版本' : '导入' }}</el-button>
      </template>
    </el-dialog>

    <el-dialog :model-value="!!versionsOf" :title="`版本：${versionsOf?.name ?? ''}`" width="min(720px, 94vw)" @close="versionsOf = null">
      <el-table :data="versions" row-key="id">
        <el-table-column label="版本" width="64" class-name="num">
          <template #default="{ row }">V{{ (row as TemplateVersion).versionNo }}</template>
        </el-table-column>
        <el-table-column label="状态" width="76">
          <template #default="{ row }">
            <StatusTag :tone="(row as TemplateVersion).status === 1 ? 'active' : 'off'">{{ (row as TemplateVersion).status === 1 ? '在用' : '停用' }}</StatusTag>
          </template>
        </el-table-column>
        <el-table-column label="上传" width="190">
          <template #default="{ row }">{{ (row as TemplateVersion).createByName ?? '—' }} <span class="dim small">{{ formatDateTime((row as TemplateVersion).createTime) }}</span></template>
        </el-table-column>
        <el-table-column label="改了什么" min-width="140">
          <template #default="{ row }">{{ (row as TemplateVersion).remark || '—' }}</template>
        </el-table-column>
        <el-table-column label="出过" width="70" class-name="num" align="right">
          <template #default="{ row }">{{ (row as TemplateVersion).usedCount ? `${(row as TemplateVersion).usedCount} 份` : '—' }}</template>
        </el-table-column>
        <el-table-column label="" width="110" :show-overflow-tooltip="false">
          <template #default="{ row }">
            <el-button link type="primary" @click="view((row as TemplateVersion).id, `${versionsOf?.name} V${(row as TemplateVersion).versionNo}`, (row as TemplateVersion).fileUrl)">看</el-button>
            <a class="link" :href="(row as TemplateVersion).fileUrl" :download="(row as TemplateVersion).fileName">下载</a>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <ExcelPreviewDialog v-model="previewing" :title="previewTitle" :load="loadPreview" :download-url="previewUrl" />
  </div>
</template>

<style scoped>
.vars {
  padding: 20px var(--lm-table-edge, 24px);
}

.vars h4 {
  margin: 0 0 6px;
}

.var {
  line-height: 1.9;
}

.small {
  font-size: 11.5px;
}

.link {
  margin-left: 8px;
  color: var(--el-color-primary);
}
</style>
