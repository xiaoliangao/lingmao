<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, type PopoverInstance } from 'element-plus'
import type { ColorOption, MaterialGroupPickSku } from '@/types/basic'
import type { BomItem, BomSku, BomSkuMode } from '@/types/techpack'
import {
  applyColorSwapToRow,
  colorCellDisplay,
  filterMaterialColorOptions,
  formatMixedColorTooltip,
  materialColorOptions,
  splitRowByStyleColor,
  type MaterialColorOption,
} from './bomColorway'
import { sizeRunsText } from './bomTable'

/**
 * 物料清单款色列的一格（RFC 031 §1）：
 * - 合成格（固定、随尺码，styleColor === null）：显示 "● 颜色名  全部款色"；点开可换全体颜色或拆成"各款色配不同的颜色"
 * - 分开格（随款色、随款色和尺码，styleColor !== null）：显示该款色用的物料颜色 / "各码不同" / 红的"没配"；点开换颜色（保规格）或"全部款色都用 X"
 * - 不分颜色的物料（skuColorId 均空）：写 "—"，点不开
 * - 只读或物料停用时只显示不弹；物料 SKU 列表复父组件缓存，打开弹层才取
 */
const props = defineProps<{
  row: BomItem
  /** 合成格传 null，分开格传对应款色 */
  styleColor: ColorOption | null
  styleColors: ColorOption[]
  sizes: string[]
  editable: boolean
  partLabel?: string
  cachedSkus?: MaterialGroupPickSku[]
  load: (materialId: string) => Promise<MaterialGroupPickSku[]>
}>()

const emit = defineEmits<{
  change: [payload: { skuMode: BomSkuMode; skus: BomSku[] }]
}>()

const popoverRef = ref<PopoverInstance>()
const localSkus = ref<MaterialGroupPickSku[] | null>(null)
const loading = ref(false)
const loadFailed = ref(false)
const popoverOpen = ref(false)
const colorSearch = ref('')

const merged = computed(() => props.styleColor == null)
const display = computed(() =>
  colorCellDisplay(props.row, props.styleColor?.id ?? null, props.sizes),
)
const materialSkus = computed(() => props.cachedSkus ?? localSkus.value)
const colorOptions = computed(() =>
  materialColorOptions(materialSkus.value ?? [], props.styleColor),
)
const showColorSearch = computed(() => colorOptions.value.length > 8)
const filteredColorOptions = computed(() => filterMaterialColorOptions(colorOptions.value, colorSearch.value))

/** 能改的块、物料启用、且不是无色配料时可点开弹层 */
const canOpen = computed(
  () => props.editable && props.row.materialStatus !== 0 && display.value.kind !== 'none',
)
/** 弹层打开期间保持挂载，避免加载过程中状态变化导致弹层闪烁卸载 */
const showPopover = computed(() => popoverOpen.value || canOpen.value)
const showMergedLine = computed(
  () => merged.value && props.styleColors.length > 1 && display.value.kind !== 'none',
)

watch(
  () => props.row.materialId,
  () => {
    localSkus.value = null
    loadFailed.value = false
  },
)

async function ensureLoaded() {
  if (materialSkus.value || loading.value) return
  loading.value = true
  loadFailed.value = false
  try {
    localSkus.value = await props.load(props.row.materialId)
  } catch {
    loadFailed.value = true
  } finally {
    loading.value = false
  }
}

function onPopoverShow() {
  popoverOpen.value = true
  colorSearch.value = ''
  void ensureLoaded()
}

function onPopoverAfterLeave() {
  popoverOpen.value = false
  colorSearch.value = ''
}

function isCurrentOption(opt: MaterialColorOption): boolean {
  if (display.value.kind !== 'color' || display.value.colors.length !== 1) return false
  const cur = display.value.colors[0]!
  return opt.colorId === cur.key || opt.colorName === cur.key
}

const currentEnabledColor = computed<MaterialColorOption | null>(() => {
  if (display.value.kind !== 'color' || display.value.colors.length !== 1) return null
  return colorOptions.value.find((opt) => isCurrentOption(opt)) ?? null
})

const popTitle = computed(() => {
  const head = [props.partLabel, props.row.materialName].filter(Boolean).join(' · ')
  const target = props.styleColor ? `${props.styleColor.name}款用` : '全部款色'
  return `${head} — ${target}`
})

const missingSizesText = computed(() => {
  if (!display.value.missingSizes.length) return ''
  return props.sizes.length
    ? sizeRunsText(props.sizes, display.value.missingSizes, { maxRuns: Number.POSITIVE_INFINITY }).full
    : display.value.missingSizes.join('、')
})

const cellTitle = computed(() => {
  const d = display.value
  const notes: string[] = []
  if (d.kind === 'mixed') {
    const detail = formatMixedColorTooltip(d, props.sizes)
    if (detail) notes.push(detail)
  } else if (d.kind === 'color') {
    notes.push(d.colors[0]!.name)
    if (d.missingSizes.length) notes.push(`${missingSizesText.value} 没配`)
  } else if (d.kind === 'missing') {
    notes.push(props.styleColor ? `${props.styleColor.name}没配` : '没配')
  } else if (d.missingSizes.length) {
    notes.push(`${missingSizesText.value} 没配`)
  }
  if (d.hasDisabled) notes.push('含已停用的 SKU')
  if (canOpen.value) notes.push('点击选颜色')
  return notes.join('；') || undefined
})

const cellAriaLabel = computed(() => {
  const scope = props.styleColor ? `${props.styleColor.name}款` : '全部款色'
  const d = display.value
  const val =
    d.kind === 'color'
      ? d.colors[0]!.name
      : d.kind === 'mixed'
        ? '各码不同'
        : d.kind === 'missing'
          ? '没配'
          : '无颜色'
  return `${props.row.materialName} ${scope}：${val}，选择物料颜色`
})

function notifySwap(res: { ok: boolean; message: string }) {
  if (!res.message) return
  if (res.ok) {
    ElMessage.success(res.message)
  } else {
    ElMessage({ type: 'warning', message: res.message, duration: 8000, showClose: true })
  }
}

function onPick(opt: MaterialColorOption) {
  const skus = materialSkus.value
  if (!skus) return
  // 已是该色且无停用/缺码时直接收起弹层
  if (
    display.value.kind === 'color' &&
    !display.value.hasDisabled &&
    !display.value.missingSizes.length &&
    isCurrentOption(opt)
  ) {
    popoverRef.value?.hide()
    return
  }
  const res = applyColorSwapToRow({
    row: props.row,
    styleColors: props.styleColors,
    sizes: props.sizes,
    materialSkus: skus,
    target: props.styleColor ? props.styleColor.id : '*',
    materialColorId: opt.colorId,
  })
  popoverRef.value?.hide()
  notifySwap(res)
  if (res.updatedCount > 0 || res.skuMode !== props.row.skuMode) {
    emit('change', { skuMode: res.skuMode, skus: res.skus })
  }
}

function onSplit() {
  popoverRef.value?.hide()
  const next = splitRowByStyleColor(props.row, props.styleColors)
  emit('change', next)
  ElMessage.success('拆成各款色一格，先都带上原来的配料')
}

function onAllSame() {
  const skus = materialSkus.value
  const target = currentEnabledColor.value
  if (!skus || !target) return
  const res = applyColorSwapToRow({
    row: props.row,
    styleColors: props.styleColors,
    sizes: props.sizes,
    materialSkus: skus,
    target: '*',
    materialColorId: target.colorId,
  })
  popoverRef.value?.hide()
  notifySwap(res)
  if (res.updatedCount > 0 || res.skuMode !== props.row.skuMode) {
    emit('change', { skuMode: res.skuMode, skus: res.skus })
  }
}
</script>

<template>
  <div class="bom-color-cell">
    <el-popover
      v-if="showPopover"
      ref="popoverRef"
      trigger="click"
      placement="bottom"
      :width="260"
      popper-class="bom-color-popover"
      @show="onPopoverShow"
      @after-leave="onPopoverAfterLeave"
    >
      <template #reference>
        <button
          type="button"
          class="color-trigger"
          :title="cellTitle"
          :aria-label="cellAriaLabel"
        >
          <span class="color-content" :class="{ 'is-merged': showMergedLine }">
            <span class="color-inner">
              <template v-if="display.kind === 'color'">
                <span
                  v-if="display.colors[0]?.hex"
                  class="color-dot"
                  :style="{ backgroundColor: display.colors[0].hex }"
                />
                <span class="color-name" :class="{ danger: display.hasDisabled }">{{ display.colors[0]?.name }}</span>
              </template>
              <span v-else-if="display.kind === 'mixed'" class="color-mixed" :class="{ danger: display.hasDisabled }">各码不同</span>
              <span v-else-if="display.kind === 'missing'" class="color-miss">没配</span>
              <span v-else class="color-none" :class="{ danger: display.hasDisabled }">—</span>

              <span v-if="merged && display.kind !== 'none'" class="color-all">全部款色</span>
              <span
                v-if="display.kind !== 'missing' && display.missingSizes.length"
                class="color-miss-sizes"
                :title="`${missingSizesText} 没配`"
              >
                {{ display.missingSizes.length }} 个码没配
              </span>
            </span>
          </span>
        </button>
      </template>

      <!-- mousedown 不往上冒：点选项重画后避免外层 document 监听当成点在外面 -->
      <div class="color-pop" @mousedown.stop>
        <div class="color-pop-title" :title="popTitle">{{ popTitle }}</div>

        <div v-if="loading" class="color-pop-state dim">加载颜色中…</div>
        <div v-else-if="loadFailed" class="color-pop-state danger">颜色加载失败，关闭后重试</div>
        <div v-else-if="!colorOptions.length" class="color-pop-state dim">这个料不分颜色</div>
        <template v-else>
          <div v-if="showColorSearch" class="color-pop-search">
            <el-input v-model="colorSearch" size="small" clearable prefix-icon="Search" placeholder="搜索颜色名或色号" />
          </div>
          <div v-if="!filteredColorOptions.length" class="color-pop-state dim">没有匹配的颜色</div>
          <div v-else class="color-pop-list" role="listbox" :aria-label="popTitle">
            <button
              v-for="opt in filteredColorOptions"
              :key="opt.colorId"
              type="button"
              role="option"
              class="color-opt"
              :class="{ active: isCurrentOption(opt) }"
              :aria-selected="isCurrentOption(opt)"
              @click="onPick(opt)"
            >
              <span
                v-if="opt.colorHex"
                class="color-dot"
                :style="{ backgroundColor: opt.colorHex }"
              />
              <span class="color-opt-name">{{ opt.colorName }}</span>
              <span v-if="opt.colorCode" class="code color-opt-code">{{ opt.colorCode }}</span>
              <el-icon v-if="isCurrentOption(opt)" class="color-opt-ck"><Check /></el-icon>
            </button>
          </div>

          <div class="color-pop-foot">
            <template v-if="merged">
              <span v-if="colorOptions.length <= 1" class="dim">这个料只有一个颜色</span>
              <span v-else-if="styleColors.length <= 1" class="dim">这款只有一个颜色</span>
              <button v-else type="button" class="foot-link" @click="onSplit">各款色配不同的颜色</button>
            </template>
            <template v-else>
              <button v-if="currentEnabledColor" type="button" class="foot-link" @click="onAllSame">
                全部款色都用 {{ currentEnabledColor.colorName }}
              </button>
              <span v-else-if="display.kind === 'missing'" class="dim">这个款色还没配，点上面选一个</span>
              <span v-else-if="display.kind === 'mixed'" class="dim">各码颜色不同，点上面统一换色</span>
              <span v-else class="dim">当前颜色已停用，点上面重选</span>
            </template>
          </div>
        </template>
      </div>
    </el-popover>

    <div v-else class="color-readonly" :title="cellTitle">
      <span class="color-content" :class="{ 'is-merged': showMergedLine }">
        <span class="color-inner">
          <template v-if="display.kind === 'color'">
            <span
              v-if="display.colors[0]?.hex"
              class="color-dot"
              :style="{ backgroundColor: display.colors[0].hex }"
            />
            <span class="color-name" :class="{ danger: display.hasDisabled }">{{ display.colors[0]?.name }}</span>
          </template>
          <span v-else-if="display.kind === 'mixed'" class="color-mixed" :class="{ danger: display.hasDisabled }">各码不同</span>
          <span v-else-if="display.kind === 'missing'" class="color-miss">没配</span>
          <span v-else class="color-none" :class="{ danger: display.hasDisabled }">—</span>

          <span v-if="merged && display.kind !== 'none'" class="color-all">全部款色</span>
          <span
            v-if="display.kind !== 'missing' && display.missingSizes.length"
            class="color-miss-sizes"
            :title="`${missingSizesText} 没配`"
          >
            {{ display.missingSizes.length }} 个码没配
          </span>
        </span>
      </span>
    </div>
  </div>
</template>

<style scoped>
.bom-color-cell {
  min-width: 0;
}

.color-trigger,
.color-readonly {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  min-height: 28px;
  padding: 3px 6px;
  margin: 0;
  font: inherit;
  color: var(--lm-ink);
  text-align: center;
  background: none;
  border: 0;
  border-radius: var(--lm-radius-sm);
}

.color-trigger {
  cursor: pointer;
  transition: background 0.12s var(--lm-ease);
}

.color-trigger:hover {
  background: var(--lm-accent-bg);
}

.color-trigger:focus-visible {
  outline: 2px solid var(--lm-accent);
  outline-offset: -2px;
}

.color-content {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  max-width: 100%;
  min-width: 0;
}

.color-content.is-merged {
  display: flex;
  gap: 8px;
  width: 100%;
}

.color-content.is-merged::before,
.color-content.is-merged::after {
  content: '';
  flex: 1 1 12px;
  height: 1px;
  background: var(--lm-line-soft);
}

.color-inner {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 2px 6px;
  align-items: center;
  justify-content: center;
  min-width: 0;
}

.color-dot {
  flex: none;
  box-sizing: border-box;
  width: 11px;
  height: 11px;
  border: 1px solid var(--lm-line);
  border-radius: 50%;
}

.color-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.color-mixed {
  color: var(--lm-ink-2);
  white-space: nowrap;
}

.color-all {
  font-size: 12px;
  color: var(--lm-muted);
  white-space: nowrap;
}

.color-none {
  color: var(--lm-muted);
}

.color-miss {
  display: inline-block;
  padding: 0 7px;
  font-size: 12px;
  line-height: 20px;
  color: var(--lm-danger-text);
  white-space: nowrap;
  background: var(--lm-danger-bg);
  border-radius: 4px;
}

.color-miss-sizes {
  font-size: 11.5px;
  color: var(--lm-danger-text);
  white-space: nowrap;
}

.danger {
  color: var(--lm-danger-text);
}

.dim {
  color: var(--lm-muted);
}

/* ---------- 弹层 ---------- */
.color-pop {
  margin: -4px;
}

.color-pop-title {
  padding: 2px 6px 6px;
  overflow: hidden;
  font-size: 12px;
  font-weight: 500;
  color: var(--lm-muted);
  text-overflow: ellipsis;
  white-space: nowrap;
  border-bottom: 1px solid var(--lm-line-soft);
}

.color-pop-state {
  padding: 10px 6px;
  font-size: 12.5px;
}

.color-pop-search {
  padding: 6px 4px 2px;
}

.color-pop-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
  max-height: 260px;
  padding: 4px 0;
  overflow-y: auto;
}

.color-opt {
  display: flex;
  gap: 8px;
  align-items: center;
  width: 100%;
  padding: 7px 8px;
  font: inherit;
  color: var(--lm-ink);
  text-align: left;
  cursor: pointer;
  background: none;
  border: 0;
  border-radius: var(--lm-radius-sm);
  transition: background 0.12s var(--lm-ease);
}

.color-opt:hover {
  background: var(--lm-hover);
}

.color-opt:focus-visible {
  outline: 2px solid var(--lm-accent);
  outline-offset: -2px;
}

.color-opt.active {
  font-weight: 600;
  color: var(--lm-accent-2);
  background: var(--lm-accent-bg);
}

.color-opt-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.color-opt-code {
  font-size: 12px;
  color: var(--lm-muted);
  white-space: nowrap;
}

.color-opt.active .color-opt-code {
  font-weight: 400;
  color: var(--lm-accent-2);
}

.color-opt-ck {
  margin-left: auto;
  color: var(--lm-accent);
}

.color-pop-foot {
  padding: 6px 6px 2px;
  font-size: 12px;
  border-top: 1px solid var(--lm-line-soft);
}

.foot-link {
  padding: 0;
  font: inherit;
  color: var(--lm-accent);
  cursor: pointer;
  background: none;
  border: 0;
}

.foot-link:hover {
  color: var(--lm-accent-2);
  text-decoration: underline;
}
</style>
