<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { fileApi } from '@/api/system'
import { craftStandardApi } from '@/api/techpack'
import { useLatestRequest } from '@/composables/useLatestRequest'
import { useUploadScope } from '@/composables/usePendingUploads'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { useUserStore } from '@/stores/user'
import type { FileVO } from '@/types/system'
import {
  CRAFT_SECTIONS,
  IMAGE_TYPES,
  type CraftImportNote,
  type CraftSection,
  type CraftStandard,
  type CraftStandardForm,
} from '@/types/techpack'
import { formatDateTime, formatFileSize } from '@/utils/format'
import { MAX_UPLOAD_SIZE } from '@/utils/request'

/**
 * 工艺单公司标准对话框（docs/api/01-资料包.md §3.17.5、§4.3，RFC 033 §6）：
 * - 两个页签：工艺说明（8 段有标准的文字）、参考页和抬头（标题格式、导出抬头 logo、测量方法 / 用针与针距两份参考文件）
 * - 有 techpack:craft:standard 权限的人能改，还能"从工艺单 Excel 取"填进来看过再保存；没有权限的人只看、能下载参考文件
 */
const visible = defineModel<boolean>({ required: true })
const emit = defineEmits<{ saved: [standard: CraftStandard] }>()

const user = useUserStore()
const canEdit = computed(() => user.hasPerm('techpack:craft:standard'))

const STANDARD_SECTIONS = CRAFT_SECTIONS.filter((s) => !s.own)
const REF_TYPES = ['xls', 'xlsx', 'pdf']
const EXCEL_TYPES = ['xls', 'xlsx']

const activeTab = ref<'texts' | 'header'>('texts')
const loading = ref(false)
const saving = ref(false)
const importing = ref(false)
const uploadingField = ref<'logo' | 'refMeasure' | 'refNeedle' | null>(null)
const meta = ref<{ updateByName: string | null; updateTime: string | null }>({ updateByName: null, updateTime: null })
const importNotes = ref<CraftImportNote[]>([])

const form = reactive<CraftStandardForm>({
  texts: STANDARD_SECTIONS.map((s) => ({ section: s.section, content: '' })),
  titleFormat: '{yy}{season}工艺单',
  logo: null,
  refMeasure: null,
  refNeedle: null,
})

const guard = useUnsavedChanges(() => (canEdit.value ? form : null), visible, { ready: () => !loading.value })
const uploads = useUploadScope()
const loadReq = useLatestRequest()
let mounted = true
onBeforeUnmount(() => { mounted = false })

const excelInputRef = ref<HTMLInputElement>()
const logoInputRef = ref<HTMLInputElement>()
const measureInputRef = ref<HTMLInputElement>()
const needleInputRef = ref<HTMLInputElement>()

const extOf = (name: string) => name.slice(name.lastIndexOf('.') + 1).toLowerCase()
const labelOf = (section: CraftSection) => STANDARD_SECTIONS.find((s) => s.section === section)?.label ?? section

function hydrate(data: CraftStandard) {
  const bySection = new Map((data.texts ?? []).map((t) => [t.section, t.content]))
  form.texts = STANDARD_SECTIONS.map((s) => ({ section: s.section, content: bySection.get(s.section) ?? '' }))
  form.titleFormat = data.titleFormat || '{yy}{season}工艺单'
  form.logo = data.logo ? { ...data.logo } : null
  form.refMeasure = data.refMeasure ? { ...data.refMeasure } : null
  form.refNeedle = data.refNeedle ? { ...data.refNeedle } : null
  meta.value = { updateByName: data.updateByName, updateTime: data.updateTime }
  importNotes.value = []
}

async function load() {
  const read = loadReq.begin()
  loading.value = true
  activeTab.value = 'texts'
  importNotes.value = []
  try {
    const data = await read.run(() => craftStandardApi.get())
    if (!read.current()) return
    hydrate(data)
    guard.markSaved()
  } finally {
    if (read.current()) loading.value = false
  }
}

watch(visible, (open) => {
  if (open) void load()
  else loadReq.cancel()
})

async function onPickExcel(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (!EXCEL_TYPES.includes(extOf(file.name))) {
    ElMessage.error('请选 .xls 或 .xlsx 格式的工艺单')
    return
  }
  if (file.size > MAX_UPLOAD_SIZE) {
    ElMessage.error(`文件太大，最大 ${MAX_UPLOAD_SIZE / 1024 / 1024}MB`)
    return
  }
  importing.value = true
  try {
    const res = await craftStandardApi.fromExcel(file)
    if (!mounted || !visible.value) return
    const map = new Map((res.texts ?? []).map((t) => [t.section, t.content]))
    let filled = 0
    for (const item of form.texts) {
      const content = map.get(item.section)
      if (content != null && content.trim()) {
        item.content = content
        filled++
      }
    }
    importNotes.value = res.notes ?? []
    activeTab.value = 'texts'
    if (filled) ElMessage.success(`取出了 ${filled} 段文字，核对后点「保存」生效`)
    else ElMessage.info('这份文件里没认出标准段落文字')
  } finally {
    importing.value = false
  }
}

async function onPickAttachment(field: 'logo' | 'refMeasure' | 'refNeedle', event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  const allowed = field === 'logo' ? IMAGE_TYPES : REF_TYPES
  if (!allowed.includes(extOf(file.name))) {
    ElMessage.error(`${field === 'logo' ? 'Logo' : '参考文件'}只收 ${allowed.join('、')}`)
    return
  }
  if (file.size > MAX_UPLOAD_SIZE) {
    ElMessage.error(`${file.name} 超过 ${MAX_UPLOAD_SIZE / 1024 / 1024}MB，传不了`)
    return
  }
  const task = uploads.begin()
  uploadingField.value = field
  let ok = false
  try {
    const uploaded: FileVO = await fileApi.upload(file)
    if (!mounted || !visible.value || !task.current()) return
    form[field] = uploaded
    ok = true
  } finally {
    if (uploadingField.value === field) uploadingField.value = null
    task.finish(ok)
  }
}

async function save() {
  if (!canEdit.value || saving.value) return
  const titleFormat = form.titleFormat.trim()
  if (!titleFormat) {
    activeTab.value = 'header'
    ElMessage.warning('请填写标题格式')
    return
  }
  if (titleFormat.length > 40) {
    activeTab.value = 'header'
    ElMessage.warning('标题格式最多 40 个字')
    return
  }
  for (const item of form.texts) {
    if (item.content.length > 4000) {
      activeTab.value = 'texts'
      ElMessage.warning(`「${labelOf(item.section)}」超过 4000 个字`)
      return
    }
  }
  saving.value = true
  try {
    if (!(await guard.waitForUploads())) return
    const payload: CraftStandardForm = {
      texts: form.texts.map((t) => ({ section: t.section, content: t.content })),
      titleFormat,
      logo: form.logo ? { url: form.logo.url, thumbUrl: form.logo.thumbUrl, name: form.logo.name, size: form.logo.size } : null,
      refMeasure: form.refMeasure ? { url: form.refMeasure.url, thumbUrl: form.refMeasure.thumbUrl, name: form.refMeasure.name, size: form.refMeasure.size } : null,
      refNeedle: form.refNeedle ? { url: form.refNeedle.url, thumbUrl: form.refNeedle.thumbUrl, name: form.refNeedle.name, size: form.refNeedle.size } : null,
    }
    await craftStandardApi.save(payload)
    let fresh: CraftStandard
    try {
      fresh = await craftStandardApi.get()
    } catch {
      fresh = { ...payload, updateByName: user.info?.nickname ?? null, updateTime: new Date().toISOString() }
    }
    guard.markSaved()
    ElMessage.success('公司标准已保存')
    emit('saved', fresh)
    visible.value = false
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    title="工艺单公司标准"
    width="min(820px, 94vw)"
    append-to-body
    class="craft-std-dialog"
    :before-close="canEdit ? guard.beforeClose : undefined"
  >
    <div v-loading="loading" class="std-body">
      <div class="std-top">
        <span class="dim">
          <template v-if="meta.updateTime">最后修改：{{ meta.updateByName ?? '—' }} · {{ formatDateTime(meta.updateTime) }}</template>
          <template v-else>还没设过公司标准</template>
          <template v-if="!canEdit"> · 只看（没有改公司标准的权限）</template>
        </span>
        <el-button v-if="canEdit" size="small" icon="Upload" :loading="importing" @click="excelInputRef?.click()">
          从工艺单 Excel 取
        </el-button>
        <input ref="excelInputRef" type="file" accept=".xls,.xlsx" hidden @change="onPickExcel" />
      </div>

      <ul v-if="importNotes.length" class="std-notes">
        <li v-for="(n, i) in importNotes" :key="i" :class="n.level">{{ n.text }}</li>
      </ul>

      <el-tabs v-model="activeTab">
        <el-tab-pane label="工艺说明（8 段）" name="texts">
          <div class="sec-list">
            <div v-for="item in form.texts" :key="item.section" class="sec-item">
              <div class="sec-label">{{ labelOf(item.section) }}</div>
              <div class="sec-val">
                <el-input
                  v-if="canEdit"
                  v-model="item.content"
                  type="textarea"
                  :autosize="{ minRows: 2, maxRows: 8 }"
                  maxlength="4000"
                  :placeholder="`输入${labelOf(item.section)}的公司标准文字`"
                />
                <div v-else class="ro-text">
                  <template v-if="item.content.trim()">{{ item.content }}</template>
                  <span v-else class="dim">还没填</span>
                </div>
              </div>
            </div>
          </div>
        </el-tab-pane>

        <el-tab-pane label="参考页和抬头" name="header">
          <el-form label-position="top" class="hdr-form">
            <el-form-item label="导出标题格式">
              <el-input v-if="canEdit" v-model="form.titleFormat" maxlength="40" placeholder="{yy}{season}工艺单" style="max-width: 360px" />
              <span v-else>{{ form.titleFormat || '—' }}</span>
              <p class="dim hint">可用占位符：<span class="code">{yy}</span> 年份后两位、<span class="code">{season}</span> 季节，例如 <span class="code">{yy}{season}工艺单</span> → 27春夏工艺单</p>
            </el-form-item>

            <el-form-item label="抬头 Logo（导出每页标题左侧）">
              <div class="file-row">
                <template v-if="form.logo">
                  <el-image
                    class="logo-thumb"
                    :src="form.logo.thumbUrl || form.logo.url"
                    :alt="form.logo.name"
                    fit="contain"
                    :preview-src-list="[form.logo.url]"
                    preview-teleported
                    hide-on-click-modal
                  />
                  <span class="fname" :title="form.logo.name">{{ form.logo.name }}</span>
                  <span class="dim small">{{ formatFileSize(form.logo.size) }}</span>
                </template>
                <span v-else class="dim">还没传 Logo</span>
                <template v-if="canEdit">
                  <el-button size="small" :loading="uploadingField === 'logo'" @click="logoInputRef?.click()">
                    {{ form.logo ? '更换' : '上传 Logo' }}
                  </el-button>
                  <el-button v-if="form.logo" link type="danger" size="small" @click="form.logo = null">清除</el-button>
                  <input ref="logoInputRef" type="file" :accept="IMAGE_TYPES.map((t) => `.${t}`).join(',')" hidden @change="(e) => onPickAttachment('logo', e)" />
                </template>
              </div>
              <p class="dim hint">支持 {{ IMAGE_TYPES.join('、') }}，最大 10MB</p>
            </el-form-item>

            <el-form-item label="参考文件：测量方法">
              <div class="file-row">
                <template v-if="form.refMeasure">
                  <el-icon class="dim"><Document /></el-icon>
                  <span class="fname" :title="form.refMeasure.name">{{ form.refMeasure.name }}</span>
                  <span class="dim small">{{ formatFileSize(form.refMeasure.size) }}</span>
                  <a :href="form.refMeasure.url" :download="form.refMeasure.name" class="dl-link">下载</a>
                </template>
                <span v-else class="dim">还没传</span>
                <template v-if="canEdit">
                  <el-button size="small" :loading="uploadingField === 'refMeasure'" @click="measureInputRef?.click()">
                    {{ form.refMeasure ? '更换' : '上传' }}
                  </el-button>
                  <el-button v-if="form.refMeasure" link type="danger" size="small" @click="form.refMeasure = null">清除</el-button>
                  <input ref="measureInputRef" type="file" accept=".xls,.xlsx,.pdf" hidden @change="(e) => onPickAttachment('refMeasure', e)" />
                </template>
              </div>
            </el-form-item>

            <el-form-item label="参考文件：用针与针距">
              <div class="file-row">
                <template v-if="form.refNeedle">
                  <el-icon class="dim"><Document /></el-icon>
                  <span class="fname" :title="form.refNeedle.name">{{ form.refNeedle.name }}</span>
                  <span class="dim small">{{ formatFileSize(form.refNeedle.size) }}</span>
                  <a :href="form.refNeedle.url" :download="form.refNeedle.name" class="dl-link">下载</a>
                </template>
                <span v-else class="dim">还没传</span>
                <template v-if="canEdit">
                  <el-button size="small" :loading="uploadingField === 'refNeedle'" @click="needleInputRef?.click()">
                    {{ form.refNeedle ? '更换' : '上传' }}
                  </el-button>
                  <el-button v-if="form.refNeedle" link type="danger" size="small" @click="form.refNeedle = null">清除</el-button>
                  <input ref="needleInputRef" type="file" accept=".xls,.xlsx,.pdf" hidden @change="(e) => onPickAttachment('refNeedle', e)" />
                </template>
              </div>
              <p class="dim hint">两份参考文件不进导出，工厂需要时从这里下载。支持 xls、xlsx、pdf，最大 10MB</p>
            </el-form-item>
          </el-form>
        </el-tab-pane>
      </el-tabs>
    </div>

    <template #footer>
      <el-button @click="visible = false">{{ canEdit ? '取消' : '关闭' }}</el-button>
      <el-button v-if="canEdit" type="primary" :loading="saving" :disabled="loading || !!uploadingField" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.std-body {
  max-height: 66vh;
  overflow-y: auto;
}

.std-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
  font-size: 12.5px;
}

.std-notes {
  padding: 8px 12px 8px 26px;
  margin: 0 0 10px;
  font-size: 12.5px;
  background: var(--lm-subtle);
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius-sm);
}

.std-notes li {
  margin: 2px 0;
}

.std-notes li.ok::marker {
  color: var(--lm-done-text);
  content: '✓  ';
}

.std-notes li.info::marker {
  color: var(--lm-muted);
  content: '·  ';
}

.std-notes li.warn {
  color: var(--lm-pending-text);
}

.std-notes li.warn::marker {
  content: '!  ';
}

.sec-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.sec-item {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--lm-line-soft);
}

.sec-item:last-child {
  padding-bottom: 0;
  border-bottom: 0;
}

.sec-label {
  flex: none;
  width: 96px;
  padding-top: 6px;
  font-size: 13px;
  font-weight: 500;
  color: var(--lm-ink);
}

.sec-val {
  flex: 1;
  min-width: 0;
}

.ro-text {
  padding-top: 6px;
  font-size: 13px;
  line-height: 1.6;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.hdr-form :deep(.el-form-item) {
  margin-bottom: 16px;
}

.hint {
  width: 100%;
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.5;
}

.file-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  width: 100%;
  font-size: 13px;
}

.logo-thumb {
  width: 72px;
  height: 36px;
  padding: 2px;
  background: var(--lm-paper);
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius-sm);
}

.fname {
  max-width: 280px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dl-link {
  font-size: 12.5px;
  color: var(--lm-accent);
  text-decoration: none;
}

.dl-link:hover {
  text-decoration: underline;
}

.small {
  font-size: 12px;
}
</style>
