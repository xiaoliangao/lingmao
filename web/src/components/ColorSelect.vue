<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { ElMessage, type FormInstance, type FormRules, type SelectInstance } from 'element-plus'
import { colorApi } from '@/api/basic'
import { sampleApi } from '@/api/sample'
import type { ColorOption } from '@/types/basic'
import type { SampleColorAlias } from '@/types/sample'
import { useUserStore } from '@/stores/user'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'

/**
 * 挑颜色（RFC 024 §2）：一个能搜的下拉，按编码、名称搜，选一个加一个；下面一排"最近用过"（最近新建的样衣、款式用过的颜色，
 * GET /api/colors/recent），点一下就加上。搜不到时下拉里出"＋ 新增颜色「…」"，当场建一个基础资料里的颜色（要 basic:basics:add）、
 * 建好就选上。只列基础资料里启用的颜色；已经选上的、exclude 里的（款式上已经有的）不列。
 * 一个颜色能有几个叫法（RFC 024 §9）：样衣上给颜色起过的名字也能搜（GET /api/samples/color-aliases，要 dev:sample:list，没有就只按基础资料搜），
 * 选项写"BK 藏青黑 · 样衣上叫 曜石黑"，一眼看出是哪个基础颜色；按这个名字挑的，aliasOf(id) 给出这个名字（样衣表单拿去当这件样衣的叫法）。
 * 颜色再多也不全摆在页面上（用户 12-05：几百个会占满）：不输入点开下拉最多列 200 个，没列出来的最后一行说还有几个、让搜。
 * 这里只管"挑"，选上的颜色由外面显示（款式是带图的卡片 ColorImages，样衣是能改名的标签 SampleColors）。
 *
 * v-model 是颜色 id 数组，按挑的先后排（款式上的颜色顺序就是它）。
 *
 *   <ColorSelect v-model="ids" :exclude="detail.colors.map((c) => c.colorId)" />
 *
 * 选中的颜色对象从 picked（defineExpose）取。外面要在 v-model 变了的时候拿新加的颜色的名字、色块，用 optionOf(id)：
 * 它直接查这里取到的颜色，不等 v-model 传回来（当场新建的颜色，picked 那时还没更新，12-05 联调发现）。byName(name) 按基础资料的名字找颜色。
 */
const props = withDefaults(defineProps<{ exclude?: string[] }>(), { exclude: () => [] })
const model = defineModel<string[]>({ required: true })
const store = useUserStore()
const canCreate = computed(() => store.hasPerm('basic:basics:add'))

const colors = ref<ColorOption[]>([])
const recent = ref<ColorOption[]>([])
/** 样衣上起过的名字，颜色 id → 名字（最近的在前） */
const aliases = ref(new Map<string, string[]>())
const loaded = ref(false)

async function loadColors() {
  colors.value = await colorApi.options()
}
onMounted(async () => {
  try {
    await loadColors()
  } finally {
    loaded.value = true
  }
  // 最近用过、样衣上的叫法只是方便，取不到不报错
  try {
    recent.value = await colorApi.recent(12)
  } catch {
    recent.value = []
  }
  if (store.hasPerm('dev:sample:list')) {
    try {
      aliases.value = groupAliases(await sampleApi.colorAliases())
    } catch {
      aliases.value = new Map()
    }
  }
})

function groupAliases(list: SampleColorAlias[]) {
  const map = new Map<string, string[]>()
  for (const a of list) map.set(a.colorId, [...(map.get(a.colorId) ?? []), a.name])
  return map
}

/** 能挑的：启用的，去掉已选的和 exclude 里的 */
const available = computed(() => {
  const hidden = new Set([...props.exclude, ...model.value])
  return colors.value.filter((c) => !hidden.has(c.id))
})

// ---------- 搜索下拉 ----------
const selectRef = ref<SelectInstance>()
const query = ref('')
/** 下拉自己的值：选一个就加进 model，马上清空，接着挑下一个 */
const choice = ref<string>()
const CREATE = '\u0000create'
const MORE = '\u0000more'
/** 下拉里最多列这么多（颜色多的时候不一次渲染几百行），搜一下就到；没列出来的在最后一行说一声 */
const MAX_SHOWN = 200

/** alias：编码、基础资料的名字都对不上，是按样衣上的叫法搜到的，写出是哪个叫法 */
interface Match {
  c: ColorOption
  alias: string | null
}
const matchedAll = computed<Match[]>(() => {
  const text = query.value.trim().toUpperCase()
  if (!text) return available.value.map((c) => ({ c, alias: null }))
  return available.value.flatMap((c): Match[] => {
    if (c.code.toUpperCase().includes(text) || c.name.toUpperCase().includes(text)) return [{ c, alias: null }]
    const alias = aliases.value.get(c.id)?.find((n) => n.toUpperCase().includes(text))
    return alias ? [{ c, alias }] : []
  })
})
const matched = computed(() => matchedAll.value.slice(0, MAX_SHOWN))
const hiddenCount = computed(() => matchedAll.value.length - matched.value.length)

/**
 * 输入的字在基础资料里一个都对不上（编码、名称都不一样），也不是样衣上某个颜色的叫法，才出"新增颜色"。
 * 是叫法就选那个颜色：再建一个同名的，一个名字就指两个颜色了（RFC 024 §9）
 */
const createText = computed(() => {
  const text = query.value.trim()
  if (!text || !canCreate.value) return ''
  const upper = text.toUpperCase()
  if (colors.value.some((c) => c.code.toUpperCase() === upper || c.name === text)) return ''
  for (const names of aliases.value.values()) if (names.includes(text)) return ''
  return text
})

const emptyText = computed(() => {
  if (!loaded.value) return '正在取颜色……'
  if (!colors.value.length) return canCreate.value ? '还没有颜色，输入名字新增' : '还没有颜色，找能改基础资料的人在 资料 › 基础 › 颜色 里加'
  if (!available.value.length && !query.value.trim()) return '启用的颜色都选上了'
  return canCreate.value ? '没有匹配的颜色' : '没有这个颜色，找能改基础资料的人在 资料 › 基础 › 颜色 里加'
})

function onFilter(text: string) {
  query.value = text
}

function onVisible(open: boolean) {
  if (!open) query.value = ''
}

function add(id: string) {
  if (!model.value.includes(id)) model.value = [...model.value, id]
}

/** 按样衣上的叫法挑的颜色 → 那个叫法 */
const pickedAlias = new Map<string, string>()

async function onPick(value: string | undefined) {
  if (!value) return
  if (value === CREATE) openCreate(query.value.trim())
  else {
    // 下拉还没收起、搜的字还在，这时取得到是按哪个叫法搜到的
    const alias = matched.value.find((m) => m.c.id === value)?.alias
    if (alias) pickedAlias.set(value, alias)
    else pickedAlias.delete(value)
    add(value)
  }
  // 清空下拉，接着挑下一个
  await nextTick()
  choice.value = undefined
}

// ---------- 最近用过 ----------
const recentShown = computed(() => {
  const ok = new Set(available.value.map((c) => c.id))
  return recent.value.filter((c) => ok.has(c.id))
})

const picked = computed(() => model.value.map((id) => colors.value.find((c) => c.id === id)).filter((c): c is ColorOption => !!c))

/** 按 id 取颜色（只要基础资料里有、是启用的）；当场新建的也取得到 */
function optionOf(id: string): ColorOption | undefined {
  return colors.value.find((c) => c.id === id)
}

/** 这个颜色是按样衣上的哪个叫法挑的；不是这么挑的给 undefined */
function aliasOf(id: string): string | undefined {
  return pickedAlias.get(id)
}

/** 基础资料里叫这个名字的颜色（只找启用的；名字全系统唯一） */
function byName(name: string): ColorOption | undefined {
  return colors.value.find((c) => c.name === name)
}

// ---------- 新增颜色（存进基础资料） ----------
const creating = ref(false)
const saving = ref(false)
const formRef = ref<FormInstance>()
const form = reactive({ code: '', name: '', hex: null as string | null })
const guard = useUnsavedChanges(form, creating)
const rules: FormRules = {
  code: [
    { required: true, message: '请输入编码', trigger: 'blur' },
    // 新建只收 2 位字母（甲方 11-18，RFC 012 §5.3），和 资料 › 基础 › 颜色 一样
    { pattern: /^\s*[A-Za-z]{2}\s*$/, message: '2 位字母，如 KQ', trigger: 'blur' },
  ],
  name: [{ required: true, message: '请输入名称', trigger: 'blur' }],
}

function openCreate(text: string) {
  selectRef.value?.blur()
  // 输入的像编码（2 位字母）就填进编码，否则当名称
  const looksLikeCode = /^[A-Za-z]{2}$/.test(text)
  Object.assign(form, { code: looksLikeCode ? text.toUpperCase() : '', name: looksLikeCode ? '' : text.slice(0, 32), hex: null })
  creating.value = true
}

async function saveColor() {
  await formRef.value?.validate()
  saving.value = true
  try {
    const name = form.name.trim()
    const id = await colorApi.create({ code: form.code.trim().toUpperCase(), name, family: null, hex: form.hex?.toUpperCase() ?? null })
    await loadColors()
    add(id)
    creating.value = false
    ElMessage.success(`加了颜色 ${name}，资料 › 基础 › 颜色 里也有了`)
  } finally {
    saving.value = false
  }
}

defineExpose({ picked, optionOf, aliasOf, byName })
</script>

<template>
  <div class="color-select">
    <div class="head">
      <el-select
        ref="selectRef"
        v-model="choice"
        class="search"
        filterable
        default-first-option
        :filter-method="onFilter"
        :loading="!loaded"
        placeholder="搜颜色：编码、名称"
        :no-match-text="emptyText"
        :no-data-text="emptyText"
        aria-label="搜颜色"
        @update:model-value="onPick"
        @visible-change="onVisible"
      >
        <el-option v-for="m in matched" :key="m.c.id" :label="`${m.c.code} ${m.c.name}`" :value="m.c.id">
          <span class="opt">
            <span class="swatch" :style="{ background: m.c.hex ?? undefined }" />
            <span class="code">{{ m.c.code }}</span>
            <span>{{ m.c.name }}</span>
            <span v-if="m.alias" class="alias">· 样衣上叫 {{ m.alias }}</span>
          </span>
        </el-option>
        <el-option v-if="hiddenCount > 0" :key="MORE" :value="MORE" disabled class="more-option">
          还有 {{ hiddenCount }} 个没列出来，输入编码、名称搜
        </el-option>
        <el-option v-if="createText" :key="CREATE" :label="createText" :value="CREATE" class="create-option">
          ＋ 新增颜色「{{ createText }}」
        </el-option>
      </el-select>
      <span class="dim count">{{ picked.length ? `选了 ${picked.length} 个` : '搜一个选一个，可以选几个' }}</span>
    </div>
    <div v-if="recentShown.length" class="recent">
      <span class="dim label">最近用过</span>
      <button v-for="c in recentShown" :key="c.id" type="button" class="chip" :title="`加上 ${c.code} ${c.name}`" @click="add(c.id)">
        <span class="swatch" :style="{ background: c.hex ?? undefined }" />
        <span class="code">{{ c.code }}</span>
        {{ c.name }}
      </button>
    </div>

    <el-dialog v-model="creating" title="新增颜色" width="min(420px, 94vw)" append-to-body :before-close="guard.beforeClose">
      <el-form ref="formRef" class="form-grid" :model="form" :rules="rules" label-position="top" @submit.prevent="saveColor">
        <el-form-item label="编码" prop="code">
          <el-input v-model="form.code" class="code" maxlength="2" placeholder="2 位字母，进 SKU 码，建好不改" />
        </el-form-item>
        <el-form-item label="名称" prop="name">
          <el-input v-model="form.name" maxlength="32" placeholder="如 卡其" />
        </el-form-item>
        <el-form-item label="色块">
          <el-color-picker v-model="form.hex" />
        </el-form-item>
      </el-form>
      <p class="dim note">存进 资料 › 基础 › 颜色，以后别的款式、样衣都能选。</p>
      <template #footer>
        <el-button @click="creating = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveColor">新增并选上</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.color-select {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}

.head {
  display: flex;
  align-items: center;
  gap: 10px;
}

/* 写深一层：放在表单里时，表单的 :deep(.el-select) { width: 100% } 会把它拉满一整行 */
.color-select .head .search {
  flex: none;
  width: 260px;
}

.count {
  font-size: 12px;
  white-space: nowrap;
}

.opt {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.create-option {
  color: var(--lm-accent);
}

.more-option {
  font-size: 12px;
}

.opt .alias {
  font-size: 12px;
  color: var(--lm-muted);
}

.recent {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.recent .label {
  margin-right: 2px;
  font-size: 12px;
}

.chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 24px;
  padding: 0 8px;
  font: inherit;
  font-size: 12px;
  color: var(--lm-ink);
  cursor: pointer;
  background: var(--lm-paper);
  border: 1px solid var(--lm-line);
  border-radius: 12px;
}

.chip:hover {
  color: var(--lm-accent);
  border-color: var(--lm-accent);
}

.swatch {
  flex: none;
  width: 12px;
  height: 12px;
  border: 1px solid var(--lm-line);
  border-radius: 3px;
}

.note {
  margin: 0;
  font-size: 12px;
}
</style>
