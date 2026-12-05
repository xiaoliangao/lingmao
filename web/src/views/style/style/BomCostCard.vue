<script setup lang="ts">
import { computed } from 'vue'
import { formatMoney } from '@/utils/format'
import type { BomCostSummary } from './bomTable'

/**
 * 物料清单顶部的预估单件成本卡（RFC 030 §3）：
 * - 只有 techpack:cost:query 权限才渲染（由父组件控制）
 * - 左边：预估单件成本 + 按基码和首色说明；核价未就绪时标"不含加工费"
 * - 右边：面料 / 辅料 / 加工费 / 其他费用 4 段比例条（只用主色深浅 + 底色）和图例；
 *   加工费、其他费用带"在核价里改"链接，点击切到核价页签
 */
const props = defineProps<{
  summary: BomCostSummary
  baseSize: string
  firstColorName: string | null
}>()

const emit = defineEmits<{
  openCost: []
}>()

const basisText = computed(() => {
  const parts: string[] = []
  if (props.baseSize) parts.push(`基码 ${props.baseSize}`)
  if (props.firstColorName) parts.push(`第一个颜色${props.firstColorName}`)
  return parts.length ? `按${parts.join('、')}，含损耗` : '含损耗'
})

interface CostSegment {
  key: 'fabric' | 'trim' | 'labor' | 'other'
  label: string
  cents: bigint
  amount: number | null
  editableInCost: boolean
}

const segments = computed<CostSegment[]>(() => [
  { key: 'fabric', label: '面料', cents: props.summary.fabricCents, amount: props.summary.fabric, editableInCost: false },
  { key: 'trim', label: '辅料', cents: props.summary.trimCents, amount: props.summary.trim, editableInCost: false },
  { key: 'labor', label: '加工费', cents: props.summary.laborCents ?? 0n, amount: props.summary.labor, editableInCost: true },
  { key: 'other', label: '其他费用', cents: props.summary.otherCents ?? 0n, amount: props.summary.other, editableInCost: true },
])

const barSegments = computed(() => {
  const total = props.summary.totalCents
  if (total <= 0n) return []
  return segments.value
    .filter((s) => s.cents > 0n)
    .map((s) => ({
      ...s,
      width: `${Number((s.cents * 10000n) / total) / 100}%`,
    }))
})
</script>

<template>
  <section class="bom-cost-card" data-testid="bom-cost-card" aria-label="预估单件成本">
    <div class="cost-left">
      <div class="cost-lbl">
        <span>预估单件成本</span>
        <span v-if="!summary.includesLabor" class="cost-nolabor">不含加工费</span>
      </div>
      <div class="cost-fig num">
        <small>¥</small>{{ formatMoney(summary.total) }}
      </div>
      <div class="cost-basis">{{ basisText }}</div>
    </div>

    <div class="cost-right">
      <div class="cost-bar" role="presentation">
        <span
          v-for="seg in barSegments"
          :key="seg.key"
          class="bar-seg"
          :class="`seg-${seg.key}`"
          :style="{ width: seg.width }"
          :title="`${seg.label} ¥${formatMoney(seg.amount)}`"
        />
      </div>
      <div class="cost-parts">
        <span v-for="seg in segments" :key="seg.key" class="cost-part">
          <i class="part-dot" :class="`seg-${seg.key}`" />
          <span class="part-label">{{ seg.label }}</span>
          <strong class="num">{{ seg.amount == null ? '—' : `¥${formatMoney(seg.amount)}` }}</strong>
          <button
            v-if="seg.editableInCost"
            type="button"
            class="cost-link"
            @click="emit('openCost')"
          >
            在核价里改
          </button>
        </span>
      </div>
    </div>
  </section>
</template>

<style scoped>
.bom-cost-card {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: 16px 28px;
  align-items: center;
  padding: 14px 18px;
  margin-bottom: 12px;
  background: var(--lm-paper);
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius-panel);
}

.cost-left {
  min-width: 176px;
}

.cost-lbl {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  font-size: 12px;
  color: var(--lm-muted);
}

.cost-nolabor {
  padding: 0 6px;
  font-size: 11px;
  line-height: 18px;
  color: var(--lm-pending-text);
  background: var(--lm-pending-bg);
  border: 1px solid var(--lm-pending-line);
  border-radius: 99px;
}

.cost-fig {
  margin-top: 2px;
  font-size: 24px;
  font-weight: 600;
  line-height: 1.2;
  color: var(--lm-ink);
  letter-spacing: -0.01em;
}

.cost-fig small {
  margin-right: 2px;
  font-size: 14px;
  font-weight: 500;
  color: var(--lm-ink-2);
}

.cost-basis {
  margin-top: 2px;
  font-size: 12px;
  color: var(--lm-muted);
}

.cost-right {
  min-width: 0;
}

.cost-bar {
  display: flex;
  height: 8px;
  overflow: hidden;
  background: var(--lm-sunken);
  border-radius: 4px;
}

.bar-seg {
  display: block;
  height: 100%;
  transition: width 0.25s var(--lm-ease);
}

.bar-seg + .bar-seg {
  box-shadow: -1px 0 0 var(--lm-paper);
}

.seg-fabric {
  background: var(--lm-accent);
}

.seg-trim {
  background: color-mix(in srgb, var(--lm-accent) 62%, var(--lm-paper));
}

.seg-labor {
  background: color-mix(in srgb, var(--lm-accent) 32%, var(--lm-paper));
}

.seg-other {
  background: var(--lm-sunken);
}

.cost-parts {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 20px;
  margin-top: 10px;
  font-size: 12.5px;
}

.cost-part {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  color: var(--lm-ink-2);
}

.part-dot {
  display: inline-block;
  flex: none;
  width: 8px;
  height: 8px;
  border-radius: 2px;
}

.part-dot.seg-other {
  border: 1px solid var(--lm-line);
}

.cost-part strong {
  font-weight: 600;
  color: var(--lm-ink);
}

.cost-link {
  padding: 0;
  font: inherit;
  font-size: 12px;
  color: var(--lm-accent);
  cursor: pointer;
  background: none;
  border: 0;
}

.cost-link:hover {
  color: var(--lm-accent-2);
  text-decoration: underline;
}

@media (max-width: 900px) {
  .bom-cost-card {
    grid-template-columns: minmax(0, 1fr);
    gap: 12px;
  }
}
</style>
