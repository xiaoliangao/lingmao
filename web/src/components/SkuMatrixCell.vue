<script setup lang="ts">
import { computed } from 'vue'
import type { MatrixColor, MatrixCell } from './SkuMatrix.vue'
import { formatQty } from '@/utils/format'

/** SkuMatrix 的一格（颜色行、尺码行两种排法共用）：能填的是输入框，不能填的显示数，没有 SKU 显示"—" */
const props = defineProps<{
  color: MatrixColor
  size: string
  cell?: MatrixCell
  qty: number
  readonly: boolean
  /** 第几个颜色、第几个尺码：记在输入框上，SkuMatrix 粘贴、方向键按它找格子 */
  r: number
  c: number
  max?: Record<string, number> | ((id: string) => number | null | undefined)
  error?: (id: string, qty: number) => string | null
  sub?: (id: string) => string | null
}>()
const emit = defineEmits<{ change: [id: string, value: number] }>()

const off = computed(() => props.color.orderable === false)
const editable = computed(() => !!props.cell && !props.readonly && !off.value && props.cell.status !== 0)
const problem = computed(() => {
  if (!props.cell) return null
  const max = typeof props.max === 'function' ? props.max(props.cell.id) : props.max?.[props.cell.id]
  if (max != null && props.qty > max) return `最多 ${formatQty(max)} 件`
  return props.error?.(props.cell.id, props.qty) ?? null
})
const title = computed(() => {
  if (!props.cell) return undefined
  if (off.value) return props.color.reason ?? '这个颜色不能下'
  if (props.cell.status === 0) return '这个 SKU 已停用'
  return problem.value ?? undefined
})
const subText = computed(() => (props.cell ? props.sub?.(props.cell.id) ?? null : null))
/** 格子按 5 位数收窄（SkuMatrix 的 .qty-input）；6、7 位（最多 9,999,999）框按位数加宽，整串数看得见 */
const inputStyle = computed(() => {
  const digits = String(props.qty || '').length
  return digits > 5 ? { minWidth: `calc(${digits}ch + 16px)` } : undefined
})

function input(event: Event) {
  const target = event.target as HTMLInputElement
  const value = target.value.trim()
  if (!/^\d{0,7}$/.test(value)) { target.value = props.qty ? String(props.qty) : ''; return }
  emit('change', props.cell!.id, value === '' ? 0 : Number(value))
}
</script>

<template>
  <td class="num cell" :class="{ bad: !!problem, stopped: cell?.status === 0, off }" :title="title">
    <template v-if="cell">
      <input v-if="editable" class="qty-input num" inputmode="numeric" :data-r="r" :data-c="c" :aria-label="`${color.name} ${size} 件数`" :value="qty || ''" :style="inputStyle" placeholder="0" @input="input" />
      <span v-else class="qty-text">{{ qty ? formatQty(qty) : '' }}</span>
      <span v-if="subText" class="sub">{{ subText }}</span>
    </template>
    <span v-else class="dim">—</span>
  </td>
</template>
