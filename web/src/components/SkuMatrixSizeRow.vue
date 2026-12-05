<script setup lang="ts">
import type { MatrixColor, MatrixCell } from './SkuMatrix.vue'
import SkuMatrixCell from './SkuMatrixCell.vue'
import { formatQty } from '@/utils/format'

/** SkuMatrix 尺码多时行列转过来的排法（RFC 025 §1）：一个尺码一行，格子按颜色排，右边是这个尺码的合计 */
const props = defineProps<{
  size: string
  /** 第几个尺码 */
  column: number
  colors: MatrixColor[]
  cells: Map<string, MatrixCell>
  quantities: Record<string, number>
  readonly: boolean
  total: number
  max?: Record<string, number> | ((id: string) => number | null | undefined)
  error?: (id: string, qty: number) => string | null
  sub?: (id: string) => string | null
}>()
const emit = defineEmits<{ change: [id: string, value: number] }>()
const cellOf = (color: MatrixColor) => props.cells.get(`${color.id}|${props.size}`)
const qtyOf = (color: MatrixColor) => { const cell = cellOf(color); return cell ? props.quantities[cell.id] ?? 0 : 0 }
</script>
<template>
  <tr>
    <td class="head-col size-head">{{ size }}</td>
    <td v-if="$slots.extra" class="extra-col"><slot name="extra" /></td>
    <SkuMatrixCell v-for="(color, r) in colors" :key="color.id" :color="color" :size="size" :cell="cellOf(color)" :qty="qtyOf(color)" :readonly="readonly" :r="r" :c="column" :max="max" :error="error" :sub="sub" @change="(id, value) => emit('change', id, value)" />
    <td class="num total-col end-col">{{ formatQty(total) }}</td>
  </tr>
</template>
