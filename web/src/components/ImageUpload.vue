<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { fileApi } from '@/api/system'
import type { FileVO } from '@/types/system'
import { provideUploadScope, useUploadScope } from '@/composables/usePendingUploads'
import { useFileDrop } from '@/composables/useFileDrop'
import { compressImage } from '@/utils/image'
import { MAX_UPLOAD_SIZE } from '@/utils/request'

/**
 * 多张图片，第一张是主图（款式、物料、样衣，PRD §5.8）。v-model 是 FileVO 数组，数组的顺序就是显示的顺序。
 * 选好的图先在浏览器里压缩再传。删除只是从数组里拿掉，文件还在服务器上（上传的文件只增不删，RFC 001 §10）
 * 图片能从电脑上直接拖到这一块上（RFC 024 §4），和点"添加图片"一样；single 的拖进来就换掉原来那张
 *
 *   <ImageUpload v-model="form.images" />                      最多 9 张
 *   <ImageUpload v-model="form.images" :max="3" />
 *   <ImageUpload :model-value="detail.images" disabled />       只看，不能改
 *   <ImageUpload v-model="images" single compact />             只有一张、只能换不能删（款式颜色的图，RFC 023 §12），小方块
 */
const props = withDefaults(
  defineProps<{ max?: number; disabled?: boolean; single?: boolean; compact?: boolean; save?: (files: FileVO[]) => Promise<void> }>(),
  { max: 9, disabled: false, single: false, compact: false },
)
const model = defineModel<FileVO[]>({ default: () => [] })

/** 正在压缩、上传的图，传完以后换成真的图 */
interface Pending {
  id: number
  name: string
  status: '排队中' | '压缩中' | '上传中'
}
const pending = ref<Pending[]>([])
let lastId = 0
const uploads = props.save ? provideUploadScope() : useUploadScope()
let mounted = true
onBeforeUnmount(() => { mounted = false })
watch(uploads.generation, () => { pending.value = [] })

const input = ref<HTMLInputElement>()
/** 还能再加几张 */
const room = computed(() => (props.single ? 1 : props.max) - model.value.length - pending.value.length)
const previews = computed(() => model.value.map((image) => image.url))

async function onPick(event: Event) {
  const target = event.target as HTMLInputElement
  const files = Array.from(target.files ?? [])
  // 清空，删掉的图还能再选一次
  target.value = ''
  await take(files)
}

/** 点选的、拖进来的都走这里：只要图片，超出张数的不要 */
async function take(files: File[]) {
  const images = files.filter((file) => file.type.startsWith('image/'))
  if (images.length < files.length) {
    ElMessage.warning('只能传图片，选中的其他文件没有添加')
  }
  // single：选了就换掉原来那张，只要一张
  const accepted = props.single ? images.slice(0, pending.value.length ? 0 : 1) : images.slice(0, Math.max(room.value, 0))
  if (!props.single && accepted.length < images.length) {
    ElMessage.warning(`最多 ${props.max} 张，多出来的 ${images.length - accepted.length} 张没有添加`)
  }
  if (accepted.length > 0) {
    await add(accepted)
  }
}

/** 放不下了：多张的满了；single 的正在传 */
const full = computed(() => (props.single ? pending.value.length > 0 : room.value <= 0))
const drop = useFileDrop({
  disabled: () => props.disabled,
  full: () => full.value,
  onFiles: (files) => void take(files),
})

async function add(files: File[]) {
  const task = uploads.begin()
  const current = () => mounted && task.current()
  const batch = files.map((file) => reactive<Pending>({ id: ++lastId, name: file.name, status: '排队中' }))
  pending.value.push(...batch)
  let success = false
  try {
    // 一张传完再传下一张：服务器同时只收两个文件，一次选几张全发出去，多的会被 429 退回（2d 走查发现）。
    // 手机上一张一张传也不会几张一起卡在弱网里
    const uploaded: FileVO[] = []
    for (const [index, file] of files.entries()) {
      batch[index]!.status = '压缩中'
      const compressed = await compressImage(file)
      if (!current()) return
      if (compressed.size > MAX_UPLOAD_SIZE) {
        ElMessage.error(`${file.name} 超过 ${MAX_UPLOAD_SIZE / 1024 / 1024}MB，传不了`)
        continue
      }
      batch[index]!.status = '上传中'
      const result = await fileApi.upload(compressed).catch(() => null)
      if (!current()) return
      if (result) uploaded.push(result)
    }
    if (uploaded.length) await applyImages((files) => (props.single ? uploaded.slice(0, 1) : [...files, ...uploaded]), current)
    success = uploaded.length === files.length
  } catch {
    if (current()) ElMessage.error('图片处理失败，请重新选择图片')
  } finally {
    const ids = new Set(batch.map((item) => item.id))
    pending.value = pending.value.filter((item) => !ids.has(item.id))
    task.finish(success)
  }
}

let queue: Promise<void> = Promise.resolve()
function applyImages(change: (files: FileVO[]) => FileVO[], current: () => boolean) {
  const work = queue.then(async () => {
    if (!mounted || !current()) return
    const files = change(model.value)
    if (props.save) await props.save(files)
    else model.value = files
  })
  queue = work.catch(() => {})
  return work
}
async function changeImages(change: (files: FileVO[]) => FileVO[]) {
  const task = uploads.begin()
  try { await applyImages(change, task.current); task.finish(true) } catch { task.finish(false) }
}
function setMain(index: number) {
  const picked = model.value[index]
  if (picked) void changeImages((files) => [picked, ...files.filter((file) => file.url !== picked.url)])
}
function remove(index: number) {
  const picked = model.value[index]
  if (picked) void changeImages((files) => files.filter((file) => file.url !== picked.url))
}
</script>

<template>
  <div class="image-upload" :class="{ compact, dragging: drop.dragging.value }" v-on="drop.listeners">
    <ul class="grid">
      <li v-for="(image, index) in model" :key="image.url" class="tile">
        <el-image
          class="thumb"
          :src="image.thumbUrl || image.url"
          :alt="image.name"
          fit="cover"
          :preview-src-list="previews"
          :initial-index="index"
          preview-teleported
          hide-on-click-modal
        />
        <span v-if="index === 0 && !single" class="main-badge">主图</span>
        <div v-if="!disabled && single" class="actions">
          <button type="button" :disabled="pending.length > 0" @click="input?.click()">换</button>
        </div>
        <div v-else-if="!disabled" class="actions">
          <button v-if="index > 0" type="button" @click="setMain(index)">设为主图</button>
          <button type="button" class="danger" @click="remove(index)">删除</button>
        </div>
      </li>
      <li v-for="item in pending" :key="`pending-${item.id}`" class="tile pending" :title="item.name">
        <el-icon class="is-loading"><Loading /></el-icon>
        <span>{{ item.status }}</span>
      </li>
      <li v-if="!disabled && room > 0">
        <button type="button" class="tile add" @click="input?.click()">
          <el-icon><Plus /></el-icon>
          <span>{{ single ? '传图' : '添加图片' }}</span>
          <small v-if="!single" class="num">{{ model.length + pending.length }} / {{ max }}</small>
        </button>
      </li>
    </ul>
    <p v-if="disabled && model.length === 0" class="empty">暂无图片</p>
    <input ref="input" type="file" accept="image/*" :multiple="!single" hidden @change="onPick" />
    <div v-if="drop.dragging.value" class="drop-mask">{{ full ? (single ? '正在传，等一下' : `最多 ${max} 张，放不下了`) : single ? '松开就换' : '松开就上传' }}</div>
  </div>
</template>

<style scoped>
.image-upload {
  position: relative;
}

.compact .drop-mask {
  font-size: 11px;
}

.grid {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.tile {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  width: 104px;
  height: 104px;
  overflow: hidden;
  background: var(--lm-greige-2);
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius);
}

.thumb {
  display: block;
  width: 100%;
  height: 100%;
}

.main-badge {
  position: absolute;
  top: 0;
  left: 0;
  padding: 1px 6px;
  font-size: 11px;
  line-height: 1.5;
  color: var(--lm-paper);
  pointer-events: none;
  background: var(--lm-ink);
  border-radius: 0 0 var(--lm-radius-sm) 0;
}

/* 操作条：鼠标移上去、键盘移到按钮上时出现；手机上没有悬停，一直显示 */
.actions {
  position: absolute;
  right: 0;
  bottom: 0;
  left: 0;
  display: flex;
  justify-content: space-around;
  background: var(--lm-paper);
  border-top: 1px solid var(--lm-line-soft);
  opacity: 0;
  transition: opacity 0.15s;
}

.tile:hover .actions,
.tile:focus-within .actions {
  opacity: 1;
}

@media (hover: none) {
  .actions {
    opacity: 1;
  }
}

.actions button {
  flex: 1;
  padding: 4px 0;
  font: inherit;
  font-size: 12px;
  color: var(--lm-muted);
  cursor: pointer;
  background: none;
  border: 0;
}

.actions button + button {
  border-left: 1px solid var(--lm-line-soft);
}

.actions button:hover {
  color: var(--lm-ink);
  background: var(--lm-hover);
}

.actions button.danger {
  color: var(--lm-danger-text);
}

.actions button.danger:hover {
  background: var(--lm-danger-bg);
}

.pending {
  gap: 6px;
  font-size: 12px;
  color: var(--lm-muted);
}

.pending .el-icon {
  font-size: 20px;
}

/* 添加：虚线框 */
.add {
  gap: 2px;
  font: inherit;
  font-size: 13px;
  color: var(--lm-muted);
  cursor: pointer;
  border-style: dashed;
}

.add .el-icon {
  margin-bottom: 4px;
  font-size: 22px;
}

.add small {
  font-size: 12px;
}

.add:hover {
  color: var(--lm-accent-2);
  background: var(--lm-accent-bg);
  border-color: var(--lm-accent);
}

.empty {
  margin: 0;
  font-size: 13px;
  color: var(--lm-muted);
}
.compact .tile {
  width: 64px;
  height: 64px;
  font-size: 11px;
}

.compact .grid {
  gap: 6px;
}
</style>
