<script setup lang="ts">
import { ref, watch } from 'vue'
import { sampleApi } from '@/api/sample'
import ColorSelect from '@/components/ColorSelect.vue'

/**
 * 样衣的颜色（RFC 023 §11）：上面点色块挑基础资料里的颜色，下面每个颜色一个小标签，能"改名"。
 * 改的名字只在这个样衣上用，不改基础资料；清空 = 跟着基础资料的名字（基础资料改了名这里自动跟着变）。
 * 改名框是能输入的下拉，列出别的样衣给这个颜色起过的名字（GET /api/samples/color-names），挑一个就行。
 *
 *   <SampleColors v-model="form.colors" />
 */
export interface SampleColorDraft {
  colorId: string
  code: string
  /** 基础资料的名字 */
  baseName: string
  hex: string | null
  /** 这个样衣上的叫法；null = 跟着基础资料 */
  name: string | null
}

const model = defineModel<SampleColorDraft[]>({ required: true })
const selectRef = ref<InstanceType<typeof ColorSelect>>()
const ids = ref<string[]>(model.value.map((c) => c.colorId))

watch(model, (list) => {
  const next = list.map((c) => c.colorId)
  if (next.join() !== ids.value.join()) ids.value = next
})

// flush: 'post'：等 ColorSelect 按新的 ids 更新完再读它的 picked；默认在它更新前跑，新点的颜色取不到名字、被丢掉（12-04 联调发现）
watch(ids, (next) => {
  const old = new Map(model.value.map((c) => [c.colorId, c]))
  const options = new Map((selectRef.value?.picked ?? []).map((c) => [c.id, c]))
  const list = next.flatMap((id): SampleColorDraft[] => {
    const kept = old.get(id)
    if (kept) return [kept]
    const o = options.get(id)
    return o ? [{ colorId: o.id, code: o.code, baseName: o.name, hex: o.hex, name: null }] : []
  })
  if (list.map((c) => c.colorId).join() !== model.value.map((c) => c.colorId).join()) model.value = list
}, { flush: 'post' })

// ---------- 改名 ----------
const renaming = ref<string | null>(null)
const text = ref('')
/** 每个颜色别人用过的名字，打开过一次就留着 */
const used = new Map<string, string[]>()

function startRename(c: SampleColorDraft) {
  renaming.value = c.colorId
  text.value = c.name ?? ''
}

async function suggest(query: string, cb: (items: { value: string }[]) => void) {
  const colorId = renaming.value
  if (!colorId) return cb([])
  let names = used.get(colorId)
  if (!names) {
    try {
      names = await sampleApi.colorNames(colorId)
    } catch {
      names = []
    }
    used.set(colorId, names)
  }
  const q = query.trim()
  cb(names.filter((n) => !q || n.includes(q)).map((value) => ({ value })))
}

function finishRename(c: SampleColorDraft) {
  if (renaming.value !== c.colorId) return
  const name = text.value.trim()
  model.value = model.value.map((x) => (x.colorId === c.colorId ? { ...x, name: name && name !== x.baseName ? name : null } : x))
  renaming.value = null
}

function remove(c: SampleColorDraft) {
  ids.value = ids.value.filter((id) => id !== c.colorId)
}
</script>

<template>
  <div class="sample-colors">
    <ColorSelect ref="selectRef" v-model="ids" />
    <div v-if="model.length" class="chips">
      <div v-for="c in model" :key="c.colorId" class="chip">
        <span class="swatch" :style="{ background: c.hex ?? 'var(--lm-line)' }" />
        <template v-if="renaming === c.colorId">
          <el-autocomplete
            v-model="text"
            size="small"
            class="rename"
            :fetch-suggestions="suggest"
            :trigger-on-focus="true"
            :maxlength="50"
            :placeholder="`空着 = 叫 ${c.baseName}`"
            autofocus
            @select="finishRename(c)"
            @keyup.enter="finishRename(c)"
          />
          <el-button link size="small" type="primary" @click="finishRename(c)">好</el-button>
          <el-button link size="small" @click="renaming = null">取消</el-button>
        </template>
        <template v-else>
          <span>{{ c.name ?? c.baseName }}</span>
          <span class="code dim">{{ c.code }}<template v-if="c.name"> · 基础资料叫 {{ c.baseName }}</template></span>
          <el-button link size="small" @click="startRename(c)">改名</el-button>
          <el-button link size="small" aria-label="不要这个颜色" @click="remove(c)">去掉</el-button>
        </template>
      </div>
    </div>
    <p v-if="model.length" class="hint">改的名字只在这个样衣上用，不改基础资料；转成款式时用基础资料的颜色</p>
  </div>
</template>

<style scoped>
/* 占满表单项那一整行（RFC 024 §3），同 ColorImages */
.sample-colors {
  width: 100%;
}

.chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}

.chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 30px;
  padding: 2px 8px;
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius);
  background: var(--lm-paper);
  font-size: 13px;
}

.swatch {
  flex: none;
  width: 12px;
  height: 12px;
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius-sm);
}

.dim {
  font-size: 12px;
  color: var(--lm-muted);
}

.rename {
  width: 180px;
}

.hint {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--lm-muted);
}
</style>
