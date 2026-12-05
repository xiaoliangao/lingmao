<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { FileVO } from '@/types/system'
import ColorSelect from '@/components/ColorSelect.vue'
import ImageUpload from '@/components/ImageUpload.vue'

/**
 * 挑颜色、每个颜色传一张图（RFC 023 §12：颜色必须有图，同一颜色的 SKU 共用这张，主图取第一个颜色的）。
 * 上面是 ColorSelect 的色块，点上的颜色在下面排成卡片，每张卡片传一张图；没图的卡片标红。
 * v-model 是 ColorDraft 数组（顺序 = 点的先后 = 款式上颜色的顺序）。新建款式、详情页"加颜色"用；
 * 复制成新款、样衣转款时预先放好几个（复制的带图，样衣的不带）。
 *
 *   <ColorImages v-model="colors" />
 *   <ColorImages v-model="adding" :exclude="detail.colors.map((c) => c.colorId)" />
 *   <ColorImages v-model="colors" :hints="{ [colorId]: '样衣上叫 曜石黑' }" />
 *
 * 保存前用 missing（defineExpose）数还有几个没图
 */
export interface ColorDraft {
  colorId: string
  code: string
  name: string
  hex: string | null
  image: FileVO | null
}

const props = withDefaults(defineProps<{ exclude?: string[]; hints?: Record<string, string> }>(), { exclude: () => [], hints: () => ({}) })
const model = defineModel<ColorDraft[]>({ required: true })

const selectRef = ref<InstanceType<typeof ColorSelect>>()
const ids = ref<string[]>(model.value.map((c) => c.colorId))

// 外面整组换了（复制、样衣转款加载完）：跟着换
watch(model, (list) => {
  const next = list.map((c) => c.colorId)
  if (next.join() !== ids.value.join()) ids.value = next
})

// 色块点了、取消了：保留已经传了图的，新点的从 ColorSelect 的选项里取名字
// 新加的颜色从 ColorSelect.optionOf 取名字（不读 picked：v-model 还没传回去时它是旧的，新点的、当场新建的颜色会被丢掉，12-04、12-05 联调发现）
watch(ids, (next) => {
  const old = new Map(model.value.map((c) => [c.colorId, c]))
  const list = next.flatMap((id): ColorDraft[] => {
    const kept = old.get(id)
    if (kept) return [kept]
    const o = selectRef.value?.optionOf(id)
    return o ? [{ colorId: o.id, code: o.code, name: o.name, hex: o.hex, image: null }] : []
  })
  if (list.map((c) => c.colorId).join() !== model.value.map((c) => c.colorId).join()) model.value = list
}, { flush: 'post' })

function imagesOf(c: ColorDraft): FileVO[] {
  return c.image ? [c.image] : []
}

function setImage(c: ColorDraft, files: FileVO[]) {
  model.value = model.value.map((x) => (x.colorId === c.colorId ? { ...x, image: files[0] ?? null } : x))
}

function remove(c: ColorDraft) {
  ids.value = ids.value.filter((id) => id !== c.colorId)
}

const missing = computed(() => model.value.filter((c) => !c.image).length)
defineExpose({ missing })
</script>

<template>
  <div class="color-images">
    <ColorSelect ref="selectRef" v-model="ids" :exclude="props.exclude" />
    <div v-if="model.length" class="cards">
      <div v-for="c in model" :key="c.colorId" class="card" :class="{ missing: !c.image }">
        <div class="head">
          <span class="swatch" :style="{ background: c.hex ?? 'var(--lm-line)' }" />
          <span class="code">{{ c.code }}</span>
          <span class="name ell">{{ c.name }}</span>
          <button type="button" class="x" :aria-label="`去掉 ${c.code} ${c.name}`" title="去掉" @click="remove(c)">
            <el-icon><Close /></el-icon>
          </button>
        </div>
        <p v-if="props.hints[c.colorId]" class="hint">{{ props.hints[c.colorId] }}</p>
        <ImageUpload :model-value="imagesOf(c)" single compact @update:model-value="(files: FileVO[]) => setImage(c, files)" />
        <p v-if="!c.image" class="need">要传一张图</p>
      </div>
    </div>
  </div>
</template>

<style scoped>
/* 占满表单项那一整行（RFC 024 §3）：el-form-item 的内容区是 flex，不写宽度会被挤到选色那块那么宽，一行只排两张卡 */
.color-images {
  width: 100%;
}

.cards {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(176px, 1fr));
  gap: 12px;
  margin-top: 12px;
}

.card {
  padding: 10px;
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius);
  background: var(--lm-paper);
}

.card.missing {
  border-color: var(--lm-danger-line);
}

.head {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 8px;
  font-size: 13px;
}

.swatch {
  flex: none;
  width: 14px;
  height: 14px;
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius-sm);
}

.name {
  flex: 1;
  min-width: 0;
}

.ell {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 去掉：小圆 ×，同样衣颜色标签、FilterBar 的条件标签 */
.x {
  display: grid;
  flex: none;
  place-items: center;
  width: 22px;
  height: 22px;
  margin-left: auto;
  padding: 0;
  font-size: 13px;
  color: var(--lm-muted);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: 50%;
}

.x:hover {
  color: var(--lm-ink);
  background: var(--lm-sunken);
}

.hint,
.need {
  margin: 0 0 6px;
  font-size: 12px;
  line-height: 1.4;
}

.hint {
  color: var(--lm-muted);
}

.need {
  margin: 6px 0 0;
  color: var(--lm-danger-text);
}
</style>
