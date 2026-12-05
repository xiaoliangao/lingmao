<script setup lang="ts">
import { computed } from 'vue'
import type { MatrixColor } from '@/components/SkuMatrix.vue'
import type { ProductionItem } from '@/types/production'
import { formatQty } from '@/utils/format'

/**
 * 生产单明细「差额」矩阵（RFC 028 §0 #9）：裁 − 下单。
 * 少裁标红、多裁标琥珀、0 不上色；带行列合计，正数带 +；限高表内滚动，表头、颜色列、合计行、合计列钉住。
 */
const props = withDefaults(
  defineProps<{
    items: ProductionItem[]
    sizes: string[]
    colors: MatrixColor[]
    maxHeight?: string | number | null
  }>(),
  { maxHeight: '400px' },
)

const itemMap = computed(() => new Map(props.items.map((it) => [`${it.colorId}|${it.sizeCode}`, it])))

function hasItem(colorId: string, size: string): boolean {
  const it = itemMap.value.get(`${colorId}|${size}`)
  return !!it && (it.qty > 0 || (it.cutQty ?? 0) > 0)
}

const displayColors = computed(() => props.colors.filter((c) => props.sizes.some((s) => hasItem(c.id, s))))
const displaySizes = computed(() => props.sizes.filter((s) => props.colors.some((c) => hasItem(c.id, s))))
const transposed = computed(() => displaySizes.value.length > 12 && displaySizes.value.length > displayColors.value.length)

const containerStyle = computed(() => {
  if (props.maxHeight == null || props.maxHeight === '' || props.maxHeight === 'none') return undefined
  return { maxHeight: typeof props.maxHeight === 'number' ? `${props.maxHeight}px` : props.maxHeight }
})

function itemAt(colorId: string, size: string): ProductionItem | undefined {
  return itemMap.value.get(`${colorId}|${size}`)
}

function diffOf(it: ProductionItem): number {
  return (it.cutQty ?? 0) - it.qty
}

function cellDiff(colorId: string, size: string): number | null {
  const it = itemAt(colorId, size)
  return it ? diffOf(it) : null
}

function cellTitle(colorId: string, size: string): string | undefined {
  const it = itemAt(colorId, size)
  if (!it) return undefined
  return `下单 ${formatQty(it.qty)} · 裁剪 ${it.cutQty == null ? '未登记' : formatQty(it.cutQty)}`
}

const colorTotals = computed(() => {
  const map: Record<string, number> = {}
  for (const c of displayColors.value) {
    let sum = 0
    for (const s of displaySizes.value) {
      const it = itemAt(c.id, s)
      if (it) sum += diffOf(it)
    }
    map[c.id] = sum
  }
  return map
})

const sizeTotals = computed(() => {
  const map: Record<string, number> = {}
  for (const s of displaySizes.value) {
    let sum = 0
    for (const c of displayColors.value) {
      const it = itemAt(c.id, s)
      if (it) sum += diffOf(it)
    }
    map[s] = sum
  }
  return map
})

const grandTotal = computed(() => props.items.reduce((sum, it) => sum + diffOf(it), 0))

function formatDiff(n: number): string {
  if (n > 0) return `+${formatQty(n)}`
  if (n < 0) return `−${formatQty(-n)}`
  return '0'
}

function toneClass(n: number | null): string {
  if (n == null || n === 0) return ''
  return n < 0 ? 'less' : 'more'
}
</script>

<template>
  <p v-if="!displayColors.length || !displaySizes.length" class="empty dim">暂无明细</p>
  <div v-else class="diff-matrix" :class="{ transposed }" :style="containerStyle">
    <table>
      <template v-if="!transposed">
        <thead>
          <tr>
            <th class="head-col">颜色 \ 尺码</th>
            <th v-for="size in displaySizes" :key="size" class="num">{{ size }}</th>
            <th class="num total-col end-col">合计</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="color in displayColors" :key="color.id">
            <td class="head-col">
              <span class="swatch" :style="{ background: color.hex ?? undefined }" />
              <span>{{ color.name }}</span>
              <span v-if="color.code" class="code dim">{{ color.code }}</span>
            </td>
            <td
              v-for="size in displaySizes"
              :key="size"
              class="num cell"
              :class="toneClass(cellDiff(color.id, size))"
              :title="cellTitle(color.id, size)"
            >
              <template v-if="cellDiff(color.id, size) !== null">{{ formatDiff(cellDiff(color.id, size)!) }}</template>
              <span v-else class="dim">—</span>
            </td>
            <td class="num total-col end-col" :class="toneClass(colorTotals[color.id] ?? 0)">
              {{ formatDiff(colorTotals[color.id] ?? 0) }}
            </td>
          </tr>
        </tbody>
        <tfoot>
          <tr>
            <td class="head-col">合计</td>
            <td
              v-for="size in displaySizes"
              :key="size"
              class="num total-col"
              :class="toneClass(sizeTotals[size] ?? 0)"
            >
              {{ formatDiff(sizeTotals[size] ?? 0) }}
            </td>
            <td class="num total-col end-col grand" :class="toneClass(grandTotal)">
              {{ formatDiff(grandTotal) }}
            </td>
          </tr>
        </tfoot>
      </template>

      <template v-else>
        <thead>
          <tr>
            <th class="head-col">尺码 \ 颜色</th>
            <th v-for="color in displayColors" :key="color.id" class="num color-th">
              <span class="swatch" :style="{ background: color.hex ?? undefined }" />{{ color.name }}<span v-if="color.code" class="code dim">{{ color.code }}</span>
            </th>
            <th class="num total-col end-col">合计</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="size in displaySizes" :key="size">
            <td class="head-col">{{ size }}</td>
            <td
              v-for="color in displayColors"
              :key="color.id"
              class="num cell"
              :class="toneClass(cellDiff(color.id, size))"
              :title="cellTitle(color.id, size)"
            >
              <template v-if="cellDiff(color.id, size) !== null">{{ formatDiff(cellDiff(color.id, size)!) }}</template>
              <span v-else class="dim">—</span>
            </td>
            <td class="num total-col end-col" :class="toneClass(sizeTotals[size] ?? 0)">
              {{ formatDiff(sizeTotals[size] ?? 0) }}
            </td>
          </tr>
        </tbody>
        <tfoot>
          <tr>
            <td class="head-col">合计</td>
            <td
              v-for="color in displayColors"
              :key="color.id"
              class="num total-col"
              :class="toneClass(colorTotals[color.id] ?? 0)"
            >
              {{ formatDiff(colorTotals[color.id] ?? 0) }}
            </td>
            <td class="num total-col end-col grand" :class="toneClass(grandTotal)">
              {{ formatDiff(grandTotal) }}
            </td>
          </tr>
        </tfoot>
      </template>
    </table>
  </div>
</template>

<style scoped>
.empty {
  padding: 12px 0;
  font-size: 12.5px;
}

.diff-matrix {
  overflow: auto;
}

table {
  min-width: 100%;
  font-size: 12.5px;
  border-collapse: separate;
  border-spacing: 0;
  border-top: 1px solid var(--lm-line-soft);
  border-left: 1px solid var(--lm-line-soft);
}

th,
td {
  padding: 5px 8px;
  text-align: right;
  border-right: 1px solid var(--lm-line-soft);
  border-bottom: 1px solid var(--lm-line-soft);
}

thead {
  position: sticky;
  top: 0;
  z-index: 3;
}

thead tr:first-child th {
  box-shadow: inset 0 1px 0 var(--lm-line-soft);
}

tfoot {
  position: sticky;
  bottom: 0;
  z-index: 3;
}

th {
  font-weight: 500;
  color: var(--lm-muted);
  white-space: nowrap;
  background: var(--lm-subtle);
}

.head-col {
  position: sticky;
  left: 0;
  z-index: 2;
  width: 1%;
  padding-right: 10px;
  text-align: left;
  white-space: nowrap;
  background: var(--lm-paper);
  box-shadow: inset 1px 0 0 var(--lm-line-soft);
}

thead .head-col,
tfoot .head-col {
  z-index: 4;
  background: var(--lm-subtle);
}

.end-col {
  position: sticky;
  right: 0;
  z-index: 2;
  width: 1%;
  background: var(--lm-subtle);
  box-shadow: inset 1px 0 0 var(--lm-line);
}

thead .end-col {
  z-index: 4;
}

tfoot td {
  font-weight: 600;
  background: var(--lm-subtle);
  box-shadow: inset 0 1px 0 var(--lm-line);
}

tfoot .head-col {
  box-shadow:
    inset 1px 0 0 var(--lm-line-soft),
    inset 0 1px 0 var(--lm-line);
}

tfoot .end-col {
  z-index: 4;
  box-shadow:
    inset 1px 0 0 var(--lm-line),
    inset 0 1px 0 var(--lm-line);
}

.swatch {
  display: inline-block;
  width: 10px;
  height: 10px;
  margin-right: 5px;
  vertical-align: -1px;
  background: var(--lm-sunken);
  border: 1px solid var(--lm-line);
  border-radius: 3px;
}

.code {
  margin-left: 4px;
  font-size: 11.5px;
}

.color-th {
  min-width: 96px;
  text-align: center;
}

.transposed table {
  min-width: 0;
}

.transposed .head-col,
.transposed .end-col {
  width: auto;
}

.cell {
  min-width: 52px;
  white-space: nowrap;
}

.total-col {
  font-weight: 600;
  background: var(--lm-subtle);
}

.less {
  color: var(--lm-danger-text);
  background: var(--lm-danger-bg);
}

.more {
  color: var(--lm-pending-text);
  background: var(--lm-pending-bg);
}
</style>
