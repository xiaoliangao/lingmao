<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { fileApi } from '@/api/system'
import { useFileDrop } from '@/composables/useFileDrop'
import { useUploadScope } from '@/composables/usePendingUploads'
import { IMAGE_TYPES, PACK_FILE_MAX, type PackFileForm } from '@/types/techpack'
import { compressImage } from '@/utils/image'
import { MAX_UPLOAD_SIZE } from '@/utils/request'

/**
 * 工艺单的工艺图（CRAFT_IMAGE 组，docs/api/01-资料包.md §4.3 第 4 条）：
 * - 一排缩图，点开看大图；草稿能传（支持独立拖放区，不和外层工艺单 Excel 拖放区互相套）、删、左右挪
 * - v-model 绑定资料包草稿共用的 files 数组，这里只读写 category === 'CRAFT_IMAGE' 的项
 */
const props = withDefaults(defineProps<{ disabled?: boolean }>(), { disabled: false })
const model = defineModel<PackFileForm[]>({ default: () => [] })

interface PendingImg {
  id: number
  name: string
  status: '排队中' | '压缩中' | '上传中'
}

const pending = ref<PendingImg[]>([])
let seq = 0
const uploads = useUploadScope()
let mounted = true
onBeforeUnmount(() => { mounted = false })
watch(uploads.generation, () => { pending.value = [] })

const inputRef = ref<HTMLInputElement>()
const images = computed(() => model.value.filter((f) => f.category === 'CRAFT_IMAGE'))
const previews = computed(() => images.value.map((f) => f.url))
const room = computed(() => PACK_FILE_MAX - images.value.length - pending.value.length)
const full = computed(() => room.value <= 0)
const ACCEPT = IMAGE_TYPES.map((t) => `.${t}`).join(',')

const extOf = (name: string) => name.slice(name.lastIndexOf('.') + 1).toLowerCase()

function onPick(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  void take(files)
}

async function take(files: File[]) {
  const valid: File[] = []
  const badNames: string[] = []
  for (const file of files) {
    if (IMAGE_TYPES.includes(extOf(file.name))) valid.push(file)
    else badNames.push(file.name)
  }
  if (badNames.length) {
    ElMessage.warning(`工艺图只收 ${IMAGE_TYPES.join('、')}，未添加：${badNames.join('、')}`)
  }
  const accepted = valid.slice(0, Math.max(room.value, 0))
  if (accepted.length < valid.length) {
    ElMessage.warning(`工艺图最多 ${PACK_FILE_MAX} 张，多出来的 ${valid.length - accepted.length} 张没有添加`)
  }
  if (!accepted.length) return

  const task = uploads.begin()
  const current = () => mounted && task.current()
  const batch = accepted.map((file) => reactive<PendingImg>({ id: ++seq, name: file.name, status: '排队中' }))
  pending.value.push(...batch)
  let ok = false
  try {
    const uploaded: PackFileForm[] = []
    for (const [i, file] of accepted.entries()) {
      batch[i]!.status = '压缩中'
      const compressed = await compressImage(file)
      if (!current()) return
      if (compressed.size > MAX_UPLOAD_SIZE) {
        ElMessage.error(`${file.name} 超过 ${MAX_UPLOAD_SIZE / 1024 / 1024}MB，传不了`)
        continue
      }
      batch[i]!.status = '上传中'
      const res = await fileApi.upload(compressed).catch(() => null)
      if (!current()) return
      if (res) uploaded.push({ category: 'CRAFT_IMAGE', ...res })
    }
    if (uploaded.length) {
      const next = [...model.value]
      const lastIdx = next.map((f) => f.category).lastIndexOf('CRAFT_IMAGE')
      next.splice(lastIdx < 0 ? next.length : lastIdx + 1, 0, ...uploaded)
      model.value = next
    }
    ok = uploaded.length === accepted.length
  } finally {
    const ids = new Set(batch.map((b) => b.id))
    pending.value = pending.value.filter((b) => !ids.has(b.id))
    task.finish(ok)
  }
}

const drop = useFileDrop({
  accept: ACCEPT,
  disabled: () => props.disabled,
  full: () => full.value,
  onFiles: (files) => void take(files),
})

function move(img: PackFileForm, step: -1 | 1) {
  const same = images.value
  const target = same[same.indexOf(img) + step]
  if (!target) return
  const next = [...model.value]
  const a = next.indexOf(img)
  const b = next.indexOf(target)
  ;[next[a], next[b]] = [next[b]!, next[a]!]
  model.value = next
}

function remove(img: PackFileForm) {
  model.value = model.value.filter((f) => f !== img)
}
</script>

<template>
  <section class="craft-images" :class="{ dragging: drop.dragging.value }" v-on="drop.listeners">
    <div class="sec-head">
      <strong>工艺图</strong>
      <span class="dim">{{ images.length }} 张</span>
      <span v-if="!disabled" class="dim small">领型示意、袋位等细节图，支持拖入 {{ IMAGE_TYPES.join('、') }}，最多 {{ PACK_FILE_MAX }} 张</span>
    </div>

    <ul v-if="images.length || pending.length || !disabled" class="strip">
      <li v-for="(img, i) in images" :key="img.url" class="tile">
        <el-image
          class="thumb"
          :src="img.thumbUrl || img.url"
          :alt="img.name"
          fit="cover"
          :preview-src-list="previews"
          :initial-index="i"
          preview-teleported
          hide-on-click-modal
        />
        <div v-if="!disabled" class="tile-acts">
          <button type="button" :disabled="i === 0" title="左移" aria-label="左移" @click="move(img, -1)">←</button>
          <button type="button" :disabled="i === images.length - 1" title="右移" aria-label="右移" @click="move(img, 1)">→</button>
          <button type="button" class="danger" title="删除" @click="remove(img)">删</button>
        </div>
      </li>

      <li v-for="item in pending" :key="`p-${item.id}`" class="tile pending" :title="item.name">
        <el-icon class="is-loading"><Loading /></el-icon>
        <span>{{ item.status }}</span>
      </li>

      <li v-if="!disabled && room > 0">
        <button type="button" class="tile add" @click="inputRef?.click()">
          <el-icon><Plus /></el-icon>
          <span>添加工艺图</span>
          <small class="num">{{ images.length + pending.length }} / {{ PACK_FILE_MAX }}</small>
        </button>
      </li>
    </ul>

    <p v-else class="dim empty">这一版没有工艺图</p>

    <input ref="inputRef" type="file" :accept="ACCEPT" multiple hidden @change="onPick" />
    <div v-if="drop.dragging.value" class="drop-mask">{{ full ? `最多 ${PACK_FILE_MAX} 张，放不下了` : '松开就上传工艺图' }}</div>
  </section>
</template>

<style scoped>
.craft-images {
  position: relative;
  padding: 12px 14px;
  background: var(--lm-paper);
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius);
}

.sec-head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px 10px;
  margin-bottom: 10px;
  font-size: 13px;
}

.small {
  font-size: 12px;
}

.strip {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  padding: 0;
  margin: 0;
  list-style: none;
}

.tile {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  width: 96px;
  height: 96px;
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

.tile-acts {
  position: absolute;
  right: 0;
  bottom: 0;
  left: 0;
  display: flex;
  background: var(--lm-paper);
  border-top: 1px solid var(--lm-line-soft);
  opacity: 0;
  transition: opacity 0.15s;
}

.tile:hover .tile-acts,
.tile:focus-within .tile-acts {
  opacity: 1;
}

@media (hover: none) {
  .tile-acts {
    opacity: 1;
  }
}

.tile-acts button {
  flex: 1;
  padding: 3px 0;
  font: inherit;
  font-size: 11.5px;
  color: var(--lm-muted);
  cursor: pointer;
  background: none;
  border: 0;
}

.tile-acts button + button {
  border-left: 1px solid var(--lm-line-soft);
}

.tile-acts button:disabled {
  color: var(--lm-disabled);
  cursor: not-allowed;
}

.tile-acts button:not(:disabled):hover {
  color: var(--lm-ink);
  background: var(--lm-hover);
}

.tile-acts button.danger {
  color: var(--lm-danger-text);
}

.tile-acts button.danger:hover {
  background: var(--lm-danger-bg);
}

.pending {
  gap: 4px;
  font-size: 12px;
  color: var(--lm-muted);
}

.add {
  gap: 2px;
  font: inherit;
  font-size: 12px;
  color: var(--lm-muted);
  cursor: pointer;
  border-style: dashed;
}

.add .el-icon {
  margin-bottom: 2px;
  font-size: 20px;
}

.add:hover {
  color: var(--lm-accent-2);
  background: var(--lm-accent-bg);
  border-color: var(--lm-accent);
}

.empty {
  margin: 0;
  font-size: 12.5px;
}
</style>
