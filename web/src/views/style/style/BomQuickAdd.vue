<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { materialApi } from '@/api/basic'
import type { PageParams } from '@/api/system'
import { useDict } from '@/composables/useDict'
import { useLatestRequest } from '@/composables/useLatestRequest'
import type { MaterialGroupPickRow } from '@/types/basic'
import { isComposing } from '@/utils/ime'
import type { BomOwner } from './bomOwner'

/**
 * 物料清单每块下方的"+ 加一行"快速搜料（RFC 030 §4）：
 * - 点"+ 加一行"展开搜索框；输入编码或名称防抖 250ms 调 materialApi.pickGroups（size: 8 + 本块物料类型条件）
 * - 上下键切换高亮，回车或点击加入（发 pick，由父组件走 onPickMaterials([row])、部位留空）
 * - 加完清空搜索框并保持焦点，方便连续加；Esc 或点别处收起；输入法拼字期间不响应回车
 * - 下拉挂到 body、按输入框位置固定定位：页签内容区裁掉溢出，辅料块又在页面最底下，挂在原地会被裁掉看不见（12-05 本机验收时发现）；
 *   下面放不下就往上开
 */
const props = defineProps<{
  owner: BomOwner
  typeParams: Record<string, string>
  existingMaterialIds: string[]
}>()

const emit = defineEmits<{
  pick: [material: MaterialGroupPickRow]
}>()

const units = useDict('unit')
const latest = useLatestRequest()

const rootRef = ref<HTMLElement>()
const inputRef = ref<HTMLInputElement>()
const dropRef = ref<HTMLElement>()
const dropStyle = ref<Record<string, string>>({})
const opened = ref(false)
const keyword = ref('')
const loading = ref(false)
const searched = ref(false)
const results = ref<MaterialGroupPickRow[]>([])
const highlight = ref(0)
const composing = ref(false)

let debounceTimer: ReturnType<typeof setTimeout> | undefined

const existingSet = computed(() => new Set(props.existingMaterialIds))

function onDocMousedown(event: MouseEvent) {
  if (!opened.value) return
  const target = event.target as Node | null
  if (target && rootRef.value?.contains(target)) return
  close()
}

/** 下拉贴着输入框：下面放得下往下开，放不下且上面更宽就往上开 */
function placeDrop() {
  const input = inputRef.value
  if (!input) return
  const rect = input.getBoundingClientRect()
  const height = dropRef.value?.offsetHeight ?? 0
  const below = window.innerHeight - rect.bottom
  const up = below < height + 8 && rect.top > below
  dropStyle.value = {
    left: `${rect.left}px`,
    ...(up ? { bottom: `${window.innerHeight - rect.top + 4}px` } : { top: `${rect.bottom + 4}px` }),
  }
}

function listenPlacement(on: boolean) {
  const method = on ? 'addEventListener' : 'removeEventListener'
  window[method]('scroll', placeDrop, true)
  window[method]('resize', placeDrop)
}

async function open() {
  opened.value = true
  document.addEventListener('mousedown', onDocMousedown)
  await nextTick()
  inputRef.value?.focus()
}

function resetSearch() {
  clearTimeout(debounceTimer)
  latest.cancel()
  loading.value = false
  searched.value = false
  results.value = []
  highlight.value = 0
}

function close() {
  listenPlacement(false)
  opened.value = false
  keyword.value = ''
  composing.value = false
  resetSearch()
  document.removeEventListener('mousedown', onDocMousedown)
}

onBeforeUnmount(() => {
  listenPlacement(false)
  clearTimeout(debounceTimer)
  document.removeEventListener('mousedown', onDocMousedown)
})

function onInput() {
  clearTimeout(debounceTimer)
  const kw = keyword.value.trim()
  if (!kw) {
    resetSearch()
    return
  }
  debounceTimer = setTimeout(() => {
    void fetchMatches(kw)
  }, 250)
}

async function fetchMatches(kw: string) {
  const read = latest.begin()
  loading.value = true
  try {
    const params: PageParams & {
      keyword?: string
      categoryId?: string
      materialTypes?: string
      excludeMaterialTypes?: string
    } = {
      page: 1,
      size: 8,
      keyword: kw,
      ...props.typeParams,
    }
    const page = await read.run(() => materialApi.pickGroups(params))
    if (!read.current() || !opened.value || keyword.value.trim() !== kw) return
    results.value = page.list.slice(0, 8)
    searched.value = true
    highlight.value = 0
  } catch {
    if (!read.current()) return
    results.value = []
    searched.value = true
  } finally {
    if (read.current()) loading.value = false
  }
}

async function selectItem(item: MaterialGroupPickRow) {
  emit('pick', item)
  keyword.value = ''
  resetSearch()
  await nextTick()
  inputRef.value?.focus()
}

function onKeydown(event: KeyboardEvent) {
  if (composing.value || isComposing(event)) return
  if (event.key === 'Escape') {
    event.preventDefault()
    close()
    return
  }
  if (event.key === 'ArrowDown') {
    if (!results.value.length) return
    event.preventDefault()
    highlight.value = Math.min(results.value.length - 1, highlight.value + 1)
    return
  }
  if (event.key === 'ArrowUp') {
    if (!results.value.length) return
    event.preventDefault()
    highlight.value = Math.max(0, highlight.value - 1)
    return
  }
  if (event.key === 'Enter') {
    event.preventDefault()
    const picked = results.value[highlight.value]
    if (picked) void selectItem(picked)
  }
}

const showDropdown = computed(() => opened.value && Boolean(keyword.value.trim()) && (loading.value || searched.value))

watch(
  [showDropdown, () => results.value.length, loading],
  async ([shown], [wasShown]) => {
    if (shown && !wasShown) listenPlacement(true)
    if (!shown) {
      if (wasShown) listenPlacement(false)
      return
    }
    placeDrop()
    // 先按"往下"放一次量出高度，再决定要不要往上开
    await nextTick()
    placeDrop()
  },
)
</script>

<template>
  <div ref="rootRef" class="bom-quick-add" :data-testid="`bom-quick-add-${owner}`">
    <button v-if="!opened" type="button" class="qa-trigger" @click="open">
      <el-icon><Plus /></el-icon>
      <span>加一行</span>
    </button>

    <div v-else class="qa-wrap">
      <input
        ref="inputRef"
        v-model="keyword"
        type="text"
        class="qa-input"
        placeholder="输入物料编码或名称"
        aria-label="输入物料编码或名称"
        @input="onInput"
        @compositionstart="composing = true"
        @compositionend="composing = false"
        @keydown="onKeydown"
      />
      <Teleport to="body">
        <!-- mousedown 不冒到 document：选中后 Vue 在冒泡途中就重画、下拉没了，document 那边会当成"点了别处"把搜索框收起 -->
        <div v-if="showDropdown" ref="dropRef" class="qa-drop" role="listbox" :style="dropStyle" @mousedown.stop>
          <div v-if="loading && !results.length" class="qa-empty">搜索中…</div>
          <div v-else-if="!results.length" class="qa-empty">没有匹配的物料</div>
          <button
            v-for="(item, idx) in results"
            :key="item.materialId"
            type="button"
            role="option"
            class="qa-item"
            :class="{ hl: idx === highlight }"
            :aria-selected="idx === highlight"
            @mouseenter="highlight = idx"
            @mousedown.prevent="selectItem(item)"
          >
            <span class="code qa-code">{{ item.code }}</span>
            <span class="qa-name" :title="item.name">{{ item.name }}</span>
            <span class="qa-meta">
              <span v-if="existingSet.has(item.materialId)" class="qa-have">已加</span>
              <span>{{ item.categoryName }}</span>
              <span>·</span>
              <span>{{ units.labelOf(item.unit) }}</span>
            </span>
          </button>
        </div>
      </Teleport>
    </div>
  </div>
</template>

<style scoped>
.bom-quick-add {
  position: relative;
  padding: 6px 0 2px;
}

.qa-trigger {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 28px;
  padding: 0 10px;
  font: inherit;
  font-size: 12.5px;
  color: var(--lm-muted);
  cursor: pointer;
  background: none;
  border: 0;
  border-radius: var(--lm-radius-sm);
  transition: color 0.12s var(--lm-ease), background 0.12s var(--lm-ease);
}

.qa-trigger:hover {
  color: var(--lm-accent);
  background: var(--lm-accent-bg);
}

.qa-wrap {
  position: relative;
  display: inline-block;
  width: min(380px, 100%);
}

.qa-input {
  width: 100%;
  height: 30px;
  padding: 0 10px;
  font: inherit;
  font-size: 13px;
  color: var(--lm-ink);
  background: var(--lm-paper);
  border: 1px solid var(--lm-accent);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-focus-ring);
  outline: none;
}

.qa-input::placeholder {
  color: var(--lm-muted);
}

.qa-drop {
  position: fixed;
  z-index: 2050;
  width: min(480px, 90vw);
  padding: 4px;
  background: var(--lm-paper);
  border: 1px solid var(--lm-line);
  border-radius: var(--lm-radius-panel);
  box-shadow: var(--lm-shadow-pop);
}

.qa-empty {
  padding: 8px 10px;
  font-size: 12.5px;
  color: var(--lm-muted);
}

.qa-item {
  display: grid;
  grid-template-columns: minmax(72px, auto) minmax(0, 1fr) auto;
  gap: 8px;
  align-items: center;
  width: 100%;
  padding: 7px 10px;
  font: inherit;
  color: var(--lm-ink);
  text-align: left;
  cursor: pointer;
  background: none;
  border: 0;
  border-radius: var(--lm-radius-sm);
}

.qa-item.hl,
.qa-item:hover {
  background: var(--lm-hover);
}

.qa-code {
  color: var(--lm-muted);
  white-space: nowrap;
}

.qa-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.qa-meta {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  font-size: 12px;
  color: var(--lm-muted);
  white-space: nowrap;
}

.qa-have {
  padding: 0 5px;
  margin-right: 2px;
  font-size: 11px;
  line-height: 17px;
  color: var(--lm-pending-text);
  background: var(--lm-pending-bg);
  border: 1px solid var(--lm-pending-line);
  border-radius: 99px;
}
</style>
