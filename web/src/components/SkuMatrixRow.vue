<script setup lang="ts">
import { computed } from 'vue'
import type { MatrixColor, MatrixCell } from './SkuMatrix.vue'
import SkuMatrixCell from './SkuMatrixCell.vue'
import { formatQty } from '@/utils/format'

/** SkuMatrix 一般的排法：一个颜色一行，格子按尺码排，右边是这个颜色的合计 */
const props = defineProps<{
  color: MatrixColor
  /** 第几个颜色 */
  row: number
  sizes: string[]
  cells: Map<string, MatrixCell>
  quantities: Record<string, number>
  readonly: boolean
  max?: Record<string, number> | ((id: string) => number | null | undefined)
  error?: (id: string, qty: number) => string | null
  sub?: (id: string) => string | null
}>()
const emit = defineEmits<{ change: [id: string, value: number] }>()
const cellOf = (size: string) => props.cells.get(`${props.color.id}|${size}`)
const qtyOf = (size: string) => { const cell = cellOf(size); return cell ? props.quantities[cell.id] ?? 0 : 0 }
const rowTotal = computed(() => props.sizes.reduce((total, size) => total + qtyOf(size), 0))
</script>
<template>
  <tr :class="{ off: color.orderable === false }" :title="color.orderable === false ? color.reason ?? undefined : undefined">
    <td class="head-col color-head"><span class="swatch" :style="{ background: color.hex ?? undefined }" /><span>{{ color.name }}</span><span v-if="color.code" class="code dim">{{ color.code }}</span><span v-if="color.orderable === false && color.reason" class="reason">{{ color.reason }}</span></td>
    <SkuMatrixCell v-for="(size, c) in sizes" :key="size" :color="color" :size="size" :cell="cellOf(size)" :qty="qtyOf(size)" :readonly="readonly" :r="row" :c="c" :max="max" :error="error" :sub="sub" @change="(id, value) => emit('change', id, value)" />
    <td class="num total-col end-col">{{ formatQty(rowTotal) }}</td>
  </tr>
</template>
