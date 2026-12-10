<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref } from 'vue'
import DictSelect from '@/components/DictSelect.vue'
import StatusTag from '@/components/StatusTag.vue'
import { useDict } from '@/composables/useDict'
import { CRAFT_PAGES, CRAFT_SECTIONS, type CraftSection, type CraftText } from '@/types/techpack'

/**
 * 工艺说明（docs/api/01-资料包.md §4.3 第 5 条，RFC 033 §5）：
 * - 照 CRAFT_PAGES 分"车间缝制""后道"两块，"注意"只在最后（后道）出现一次
 * - 每段左边段名和标签（公司标准 / 本款改过 / 本款填），中间文字或输入框，右边"改这一段""恢复成标准"（草稿）
 * - 用公司标准的段默认显示两行灰字，能"展开"看全文
 * - 包装方式是字典下拉（packing_mode）
 */
const props = withDefaults(
  defineProps<{
    disabled?: boolean
    /** 草稿时用公司标准的段跟着最新的公司标准走；生效/作废版照冻结的内容显示 */
    isDraft?: boolean
    /** 公司标准修改后实时同步进草稿展示，不污染草稿脏状态 */
    liveStandard?: Partial<Record<CraftSection, string>>
    /** 点击"恢复成标准"时取当前公司标准文本 */
    resolveStandard?: (section: CraftSection) => Promise<string>
  }>(),
  { disabled: false, isDraft: false, liveStandard: () => ({}), resolveStandard: undefined },
)

const texts = defineModel<CraftText[]>('texts', { required: true })
const packingMode = defineModel<string | null>('packingMode', { default: null })

const packingDict = useDict('packing_mode')
const sectionMetaMap = new Map(CRAFT_SECTIONS.map((s) => [s.section, s]))

/** 按 CRAFT_PAGES 分两块，"注意"只出一次（留在后道末尾，和 CRAFT_SECTIONS 顺序一致） */
const pageBlocks = computed(() =>
  CRAFT_PAGES.map((page, pageIdx) => ({
    title: page.title,
    items: page.groups
      .flatMap((g) => g.items)
      .filter((item) => !(item === 'NOTE' && pageIdx === 0)),
  })),
)

const textBySection = computed(() => {
  const map = new Map<CraftSection, CraftText>()
  for (const t of texts.value) map.set(t.section, t)
  return map
})

function ensureText(section: CraftSection): CraftText {
  const hit = textBySection.value.get(section)
  if (hit) return hit
  const meta = sectionMetaMap.get(section)
  const created: CraftText = { section, content: '', standard: !meta?.own }
  texts.value.push(created)
  return created
}

function isOwn(section: CraftSection): boolean {
  return !!sectionMetaMap.get(section)?.own
}

function sectionLabel(section: CraftSection): string {
  return sectionMetaMap.get(section)?.label ?? section
}

/** 展示用文字：草稿且用公司标准时优先取最新同步的公司标准 */
function displayedStandardText(section: CraftSection): string {
  const item = ensureText(section)
  if (props.isDraft && item.standard && props.liveStandard && section in props.liveStandard) {
    return props.liveStandard[section] ?? ''
  }
  return item.content
}

/** 这一段现在有没有公司标准。草稿里没有的段：上传的字算"本款填"，也没有"恢复成标准"可点 */
function hasStandard(section: CraftSection): boolean {
  return !!props.liveStandard?.[section]?.trim()
}

function tagOf(section: CraftSection): { label: string; tone: 'active' | 'off' | 'progress' } {
  if (isOwn(section)) return { label: '本款填', tone: 'active' }
  const item = ensureText(section)
  if (item.standard) return { label: '公司标准', tone: 'off' }
  return props.isDraft && !hasStandard(section) ? { label: '本款填', tone: 'active' } : { label: '本款改过', tone: 'progress' }
}

const expanded = ref<Set<CraftSection>>(new Set())
function isExpanded(section: CraftSection): boolean {
  return expanded.value.has(section)
}
function toggleExpand(section: CraftSection) {
  const next = new Set(expanded.value)
  if (next.has(section)) next.delete(section)
  else next.add(section)
  expanded.value = next
}
function canCollapse(text: string): boolean {
  return text.includes('\n') || text.length > 52
}

const restoring = ref<CraftSection | null>(null)
const rootRef = ref<HTMLElement>()

async function editSection(section: CraftSection) {
  const item = ensureText(section)
  item.content = displayedStandardText(section)
  item.standard = false
  await nextTick()
  const ta = rootRef.value?.querySelector<HTMLTextAreaElement>(`[data-craft-section="${section}"] textarea`)
  ta?.focus()
}

async function restoreSection(section: CraftSection) {
  const item = ensureText(section)
  restoring.value = section
  try {
    const std = props.resolveStandard ? await props.resolveStandard(section) : (props.liveStandard?.[section] ?? '')
    item.standard = true
    item.content = std
  } finally {
    if (restoring.value === section) restoring.value = null
  }
}

// ---------- 生效前检查点击跳转高亮（2.4 秒） ----------
const flashSection = ref<CraftSection | null>(null)
let flashTimer: ReturnType<typeof setTimeout> | undefined
onBeforeUnmount(() => { clearTimeout(flashTimer) })

async function focusSection(section: CraftSection) {
  clearTimeout(flashTimer)
  flashSection.value = section
  flashTimer = setTimeout(() => { flashSection.value = null }, 2400)
  await nextTick()
  const el = rootRef.value?.querySelector<HTMLElement>(`[data-craft-section="${section}"]`)
  el?.scrollIntoView({ behavior: 'smooth', block: 'center' })
}

defineExpose({ focusSection })
</script>

<template>
  <div ref="rootRef" class="craft-texts">
    <section v-for="blk in pageBlocks" :key="blk.title" class="page-block">
      <div class="block-head">
        <strong>{{ blk.title }}</strong>
      </div>
      <div class="rows">
        <template v-for="itemKey in blk.items" :key="itemKey">
          <!-- 包装方式 -->
          <div v-if="itemKey === 'PACK'" class="text-row">
            <div class="row-label">
              <span class="sec-name">包装方式</span>
              <StatusTag tone="active">本款填</StatusTag>
            </div>
            <div class="row-body">
              <DictSelect v-if="!disabled" v-model="packingMode" type="packing_mode" size="small" clearable placeholder="选包装方式" class="pack-sel" />
              <span v-else>{{ packingMode ? packingDict.labelOf(packingMode) : '—' }}</span>
            </div>
            <div v-if="!disabled" class="row-acts" />
          </div>

          <!-- 文本段落 -->
          <div
            v-else
            :data-craft-section="itemKey"
            class="text-row"
            :class="{ 'is-flash': flashSection === itemKey }"
          >
            <div class="row-label">
              <span class="sec-name">{{ sectionLabel(itemKey) }}</span>
              <StatusTag :tone="tagOf(itemKey).tone">{{ tagOf(itemKey).label }}</StatusTag>
            </div>

            <div class="row-body">
              <!-- 公司标准段落：两行灰字，可展开 -->
              <template v-if="!isOwn(itemKey) && ensureText(itemKey).standard">
                <template v-if="displayedStandardText(itemKey).trim()">
                  <div class="std-text" :class="{ clamped: !isExpanded(itemKey) }">{{ displayedStandardText(itemKey) }}</div>
                  <button
                    v-if="canCollapse(displayedStandardText(itemKey))"
                    type="button"
                    class="link-btn small"
                    @click="toggleExpand(itemKey)"
                  >
                    {{ isExpanded(itemKey) ? '收起' : '展开' }}
                  </button>
                </template>
                <span v-else class="dim">还没设公司标准</span>
              </template>

              <!-- 本款填 / 本款改过 -->
              <template v-else>
                <el-input
                  v-if="!disabled"
                  v-model="ensureText(itemKey).content"
                  type="textarea"
                  :autosize="{ minRows: 2, maxRows: 10 }"
                  maxlength="4000"
                  :placeholder="isOwn(itemKey) ? `填写${sectionLabel(itemKey)}（没有就空着）` : `填写本款${sectionLabel(itemKey)}`"
                />
                <div v-else class="own-text">
                  <template v-if="ensureText(itemKey).content.trim()">{{ ensureText(itemKey).content }}</template>
                  <span v-else class="dim">—</span>
                </div>
              </template>
            </div>

            <div v-if="!disabled" class="row-acts">
              <template v-if="!isOwn(itemKey)">
                <el-button v-if="ensureText(itemKey).standard" link size="small" @click="editSection(itemKey)">改这一段</el-button>
                <el-button v-else-if="hasStandard(itemKey)" link size="small" :loading="restoring === itemKey" @click="restoreSection(itemKey)">恢复成标准</el-button>
              </template>
            </div>
          </div>
        </template>
      </div>
    </section>
  </div>
</template>

<style scoped>
.craft-texts {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.page-block {
  padding: 12px 14px;
  background: var(--lm-paper);
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius);
}

.block-head {
  margin-bottom: 8px;
  font-size: 13px;
}

.rows {
  display: flex;
  flex-direction: column;
}

.text-row {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 8px 6px;
  border-top: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius-sm);
  transition: background 0.3s;
}

.text-row.is-flash {
  background: var(--lm-pending-bg);
}

.row-label {
  display: flex;
  flex: none;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  width: 112px;
}

.sec-name {
  font-size: 13px;
  font-weight: 500;
  color: var(--lm-ink);
}

.row-body {
  flex: 1;
  min-width: 0;
  font-size: 13px;
}

.row-acts {
  flex: none;
  width: 82px;
  text-align: right;
}

.std-text {
  line-height: 1.6;
  color: var(--lm-muted);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.std-text.clamped {
  display: -webkit-box;
  overflow: hidden;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.own-text {
  line-height: 1.6;
  color: var(--lm-ink);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.pack-sel {
  width: 180px;
}

.link-btn {
  padding: 0;
  margin-top: 2px;
  font: inherit;
  color: var(--lm-accent);
  cursor: pointer;
  background: none;
  border: 0;
}

.link-btn:hover {
  text-decoration: underline;
}

.small {
  font-size: 12px;
}

@media (max-width: 700px) {
  .text-row {
    flex-wrap: wrap;
  }

  .row-label {
    flex-direction: row;
    align-items: center;
    width: 100%;
  }

  .row-acts {
    width: auto;
  }
}
</style>
