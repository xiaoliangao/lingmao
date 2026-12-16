<script setup lang="ts" generic="T">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import DocAttachments from '@/components/doc/DocAttachments.vue'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import type { OcrTask } from '@/types/ocr'
import type { FileVO } from '@/types/system'

/**
 * 照片、PDF 认成一张表，人核对后交给后面的步骤（RFC 022 §4 对账单比对、RFC 023 §3 BOM 导入），两步：
 * 1. 传照片、PDF（几页一起传，按页的顺序）→「开始识别」：一页十几秒，最多 20 页
 * 2. 左边原件、右边认出的表，对着改（拿不准的地方列在上面）；第一行是表头 → 点 submitText 的按钮：调 submit，成功发出 done
 * 接口由用的地方传进来（绑好了单据、版本号）：
 *   <RecognizeDialog v-model="visible" :title="`识别对方的对账单：${no}`" submit-text="用这个表比对"
 *                    :recognize="recognizeFiles" :submit="compareChecked" @done="onCompared" />
 * submit 返回 undefined 是单据被别人改了（用的地方已经刷新、提示过），对话框直接关、不发 done。
 * hint、checkHint 是两步各自的一句提示，不给用默认的
 */
const props = withDefaults(defineProps<{
  title: string
  submitText: string
  /** 同一路由下给不同目标/版本打开时传身份，避免识别草稿串到另一份单据 */
  draftIdentity?: string | null
  hint?: string
  checkHint?: string
  recognize: (files: FileVO[]) => Promise<OcrTask>
  submit: (taskId: string, rows: string[][]) => Promise<T | undefined>
}>(), {
  hint: '拍清楚、拍全，几页一起传（按页的顺序）。照片会发给管理员配的模型服务，一页大概十几秒',
  checkHint: '对着原件改，第一行是表头',
})
const emit = defineEmits<{ done: [result: T, task: OcrTask, rows: string[][]] }>()
const visible = defineModel<boolean>({ required: true })

const files = ref<FileVO[]>([])
const task = ref<OcrTask | null>(null)
const rows = ref<string[][]>([])
const recognizing = ref(false)
const comparing = ref(false)
// 识别完的表在核对时刷新了页面，重新打开对话框能恢复草稿（接着核对，不用再识别一遍）
type Draft = { files: FileVO[]; task: OcrTask | null; rows: string[][] }
const guard = useUnsavedChanges((): Draft => ({ files: files.value, task: task.value, rows: rows.value }), visible, {
  identity: () => props.draftIdentity || null,
  restore: (value) => {
    const d = value as Draft
    files.value = d.files ?? []
    task.value = d.task ?? null
    rows.value = d.rows ?? []
  },
})

watch(visible, (open) => {
  if (open) {
    files.value = []
    task.value = null
    rows.value = []
  }
}, { flush: 'sync' })

const images = computed(() => (task.value?.files ?? []).filter((f) => /\.(jpe?g|png|webp)$/i.test(f.name)))
const pdfs = computed(() => (task.value?.files ?? []).filter((f) => /\.pdf$/i.test(f.name)))
const width = computed(() => Math.max(1, ...rows.value.map((r) => r.length)))

async function start() {
  if (!files.value.length) {
    ElMessage.warning('先传照片或 PDF')
    return
  }
  recognizing.value = true
  try {
    const t = await props.recognize(files.value)
    task.value = t
    rows.value = t.rows.map((r) => [...r])
  } finally {
    recognizing.value = false
  }
}

function addRow(after: number) {
  rows.value.splice(after + 1, 0, Array.from({ length: width.value }, () => ''))
}
function removeRow(i: number) {
  rows.value.splice(i, 1)
}
function addColumn() {
  rows.value.forEach((r) => r.push(''))
}

async function runCompare() {
  const t = task.value
  if (!t) return
  const table = rows.value.filter((r) => r.some((c) => c.trim()))
  if (table.length < 2) {
    ElMessage.warning('表里至少要有表头和一行数')
    return
  }
  comparing.value = true
  try {
    const r = await props.submit(t.id, table)
    visible.value = false
    if (r !== undefined) emit('done', r, t, table)
  } finally {
    comparing.value = false
  }
}

const usage = computed(() => {
  const t = task.value
  if (!t) return ''
  return `${t.pages} 页，${(t.durationMs / 1000).toFixed(0)} 秒，${t.model}`
})
</script>

<template>
  <el-dialog v-model="visible" :title="title" :width="task ? 'min(1280px, 96vw)' : 'min(560px, 94vw)'"
    :before-close="guard.beforeClose" :close-on-click-modal="false" top="4vh">
    <template v-if="!task">
      <DocAttachments v-model="files" :max="10" accept="image/jpeg,image/png,image/webp,.pdf" />
      <p class="dim small">{{ hint }}</p>
    </template>

    <div v-else class="check">
      <div class="originals">
        <el-image v-for="(f, i) in images" :key="f.url" :src="f.url" :preview-src-list="images.map((x) => x.url)" :initial-index="i"
          fit="contain" class="photo" :alt="f.name" />
        <a v-for="f in pdfs" :key="f.url" class="link pdf" :href="f.url" target="_blank" rel="noopener">{{ f.name }}（新窗口打开）</a>
      </div>
      <div class="table-side">
        <el-alert v-if="task.unclear.length" type="warning" :closable="false" show-icon class="unclear"
          :title="`模型拿不准的地方（${task.unclear.length} 处），对着原件看一下`">
          <ul>
            <li v-for="(u, i) in task.unclear" :key="i">{{ u }}</li>
          </ul>
        </el-alert>
        <p class="dim small">认出来的表（{{ usage }}）：{{ checkHint }}</p>
        <div class="grid-wrap">
          <table class="grid">
            <tbody>
              <tr v-for="(r, i) in rows" :key="i" :class="{ head: i === 0 }">
                <td class="no">{{ i === 0 ? '表头' : i }}</td>
                <td v-for="(_, c) in width" :key="c">
                  <input v-model="r[c]" :aria-label="`第 ${i} 行第 ${c + 1} 列`" />
                </td>
                <td class="ops">
                  <el-button link size="small" title="下面加一行" @click="addRow(i)">＋</el-button>
                  <el-button v-if="i > 0" link size="small" type="danger" title="删掉这一行" @click="removeRow(i)">删</el-button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <el-button link type="primary" size="small" class="add-col" @click="addColumn">加一列</el-button>
      </div>
    </div>

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <template v-if="!task">
        <el-button type="primary" :loading="recognizing" :disabled="!files.length" @click="start">
          {{ recognizing ? '识别中，请稍等…' : '开始识别' }}
        </el-button>
      </template>
      <template v-else>
        <el-button @click="task = null">重新传</el-button>
        <el-button type="primary" :loading="comparing" @click="runCompare">{{ submitText }}</el-button>
      </template>
    </template>
  </el-dialog>
</template>

<style scoped>
.small {
  font-size: 12px;
}

.check {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(0, 3fr);
  gap: 16px;
  height: min(72vh, 760px);
}

.originals {
  overflow: auto;
  display: flex;
  flex-direction: column;
  gap: 10px;
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius-sm);
  padding: 8px;
  background: var(--lm-sunken);
}

.photo {
  width: 100%;
  min-height: 200px;
}

.pdf {
  display: block;
  padding: 8px 4px;
}

.table-side {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}

.unclear {
  margin-bottom: 8px;
}

.unclear ul {
  margin: 4px 0 0;
  padding-left: 18px;
}

.grid-wrap {
  flex: 1;
  overflow: auto;
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius-sm);
}

.grid {
  border-collapse: collapse;
  font-size: 13px;
}

.grid td {
  border-bottom: 1px solid var(--lm-line-soft);
  border-right: 1px solid var(--lm-line-soft);
  padding: 0;
}

.grid td.no {
  min-width: 40px;
  padding: 0 6px;
  color: var(--lm-muted);
  text-align: right;
  font-variant-numeric: tabular-nums;
}

/* 加行、删行一直看得见：列多了表格横着滚，这一列钉在右边 */
.grid td.ops {
  position: sticky;
  right: 0;
  white-space: nowrap;
  padding: 0 4px;
  border-right: none;
  border-left: 1px solid var(--lm-line-soft);
  background: var(--lm-paper);
}

.grid tr.head td.ops {
  background: var(--lm-sunken);
}

.grid input {
  width: 110px;
  border: none;
  padding: 6px 8px;
  font: inherit;
  background: transparent;
  color: var(--lm-ink);
}

.grid input:focus {
  outline: 2px solid var(--lm-focus-ring);
  outline-offset: -2px;
  background: var(--lm-paper);
}

.grid tr.head input {
  font-weight: 600;
}

.grid tr.head {
  background: var(--lm-sunken);
}

.add-col {
  align-self: flex-start;
  margin-top: 6px;
}
</style>
