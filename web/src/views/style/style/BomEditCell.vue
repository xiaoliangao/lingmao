<script setup lang="ts">
import { nextTick, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { isComposing } from '@/utils/ime'
import { validateInlineNumber, type BomInlineField } from './bomTable'

/**
 * 物料清单表内直接编辑格（RFC 030 §1）：
 * - 点击或聚焦后按回车变成输入框；回车保存并通知父组件跳到同一块下一行，Esc 取消，失焦保存
 * - 数字列照对话框限制校验（用量 4 位、损耗 0–100 且 2 位、单价 4 位），不合法不保存并提示
 * - 悬停或聚焦时右下角出现往下填小方块，点击发 fill-down
 */
const props = withDefaults(
  defineProps<{
    modelValue: number | string | null | undefined
    editable: boolean
    editing: boolean
    field: BomInlineField
    label: string
    displayText: string
    suffix?: string
    align?: 'left' | 'right'
    maxlength?: number
    canFillDown?: boolean
  }>(),
  {
    suffix: '',
    align: 'right',
    maxlength: undefined,
    canFillDown: false,
  },
)

const emit = defineEmits<{
  start: []
  commit: [value: number | string | null, moveNext: boolean]
  cancel: []
  fillDown: []
}>()

const inputRef = ref<HTMLInputElement>()
const draftText = ref('')
const composing = ref(false)
let skipBlur = false

watch(
  () => props.editing,
  async (on) => {
    if (!on) return
    skipBlur = false
    composing.value = false
    draftText.value = props.modelValue == null ? '' : String(props.modelValue)
    await nextTick()
    inputRef.value?.focus()
    inputRef.value?.select()
  },
  { immediate: true },
)

function beginEdit() {
  if (!props.editable || props.editing) return
  emit('start')
}

function onDisplayKeydown(event: KeyboardEvent) {
  // 只认焦点在格子本身上按的键；输入框里的回车不能冒到这里（见 onEnter）
  if (event.target !== event.currentTarget || isComposing(event)) return
  if (event.key === 'Enter') {
    event.preventDefault()
    beginEdit()
  }
}

function submit(moveNext: boolean) {
  if (skipBlur) return
  skipBlur = true
  if (props.field === 'remark') {
    const text = draftText.value.trim()
    emit('commit', text ? text : null, moveNext)
    return
  }
  const checked = validateInlineNumber(draftText.value, props.field)
  if (!checked.ok) {
    ElMessage.warning(checked.message)
    emit('cancel')
    return
  }
  emit('commit', checked.value, moveNext)
}

function onEnter(event: KeyboardEvent) {
  if (composing.value || isComposing(event)) return
  event.preventDefault()
  // 必须拦住冒泡：提交后 Vue 在两个监听器之间就重新渲染了，这一格已经不在编辑，
  // 回车冒到外层 onDisplayKeydown 会把编辑又抢回这一格，下一行刚聚焦的输入框随即失焦、编辑结束
  event.stopPropagation()
  submit(true)
}

function onEsc() {
  skipBlur = true
  emit('cancel')
}

function onBlur() {
  if (skipBlur) {
    skipBlur = false
    return
  }
  submit(false)
}
</script>

<template>
  <div
    class="bom-edit-cell"
    :class="{
      editable,
      editing,
      left: align === 'left',
      right: align === 'right',
    }"
    :tabindex="editable && !editing ? 0 : undefined"
    :role="editable && !editing ? 'button' : undefined"
    :aria-label="editable && !editing ? `${label}：${displayText || '未填'}，点击修改` : undefined"
    @click="beginEdit"
    @keydown="onDisplayKeydown"
  >
    <input
      v-if="editing"
      ref="inputRef"
      v-model="draftText"
      type="text"
      class="bom-edit-input"
      :class="{ num: field !== 'remark' }"
      :inputmode="field === 'remark' ? undefined : 'decimal'"
      :maxlength="maxlength"
      :aria-label="label"
      @compositionstart="composing = true"
      @compositionend="composing = false"
      @keydown.enter="onEnter"
      @keydown.esc.prevent.stop="onEsc"
      @blur="onBlur"
      @click.stop
    />
    <template v-else>
      <span
        class="bom-edit-val"
        :class="{ num: field !== 'remark', ellipsis: field === 'remark' }"
        :title="field === 'remark' && displayText ? displayText : undefined"
      >
        <template v-if="displayText !== ''">
          {{ displayText }}<span v-if="suffix" class="bom-edit-suffix" :class="{ pct: suffix === '%' }">{{ suffix }}</span>
        </template>
        <span v-else class="dim">—</span>
      </span>
      <button
        v-if="editable && canFillDown"
        type="button"
        class="bom-fill-handle"
        title="往下填满这一块"
        aria-label="往下填满这一块"
        @mousedown.stop.prevent
        @click.stop="emit('fillDown')"
      />
    </template>
  </div>
</template>

<style scoped>
.bom-edit-cell {
  position: relative;
  display: flex;
  align-items: center;
  min-width: 0;
  min-height: 28px;
  padding: 0 6px;
  /* 只往左右伸：表格的 .cell 裁掉溢出，上下伸出去，编辑框的上下边会被裁掉 */
  margin: 0 -6px;
  border-radius: var(--lm-radius-sm);
  transition: box-shadow 0.12s var(--lm-ease), background 0.12s var(--lm-ease);
}

.bom-edit-cell.right {
  justify-content: flex-end;
}

.bom-edit-cell.left {
  justify-content: flex-start;
}

.bom-edit-cell.editable {
  cursor: text;
}

.bom-edit-cell.editable:hover:not(.editing) {
  box-shadow: inset 0 0 0 1px var(--lm-line-strong);
}

.bom-edit-cell.editing {
  background: var(--lm-paper);
  box-shadow: inset 0 0 0 2px var(--lm-accent);
}

.bom-edit-input {
  width: 100%;
  min-width: 0;
  height: 24px;
  padding: 0;
  font: inherit;
  color: var(--lm-ink);
  background: transparent;
  border: 0;
  outline: none;
}

.bom-edit-cell.right .bom-edit-input {
  text-align: right;
}

.bom-edit-cell.left .bom-edit-input {
  text-align: left;
}

.bom-edit-val {
  min-width: 0;
  white-space: nowrap;
}

.bom-edit-val.ellipsis {
  display: block;
  width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bom-edit-suffix {
  margin-left: 4px;
  color: var(--lm-muted);
}

.bom-edit-suffix.pct {
  margin-left: 1px;
}

.bom-fill-handle {
  position: absolute;
  right: 0;
  bottom: 0;
  width: 8px;
  height: 8px;
  padding: 0;
  cursor: crosshair;
  background: var(--lm-accent);
  border: 1px solid var(--lm-paper);
  opacity: 0;
  pointer-events: none;
  transition: opacity 0.12s var(--lm-ease);
}

.bom-edit-cell:hover .bom-fill-handle,
.bom-edit-cell:focus-within .bom-fill-handle {
  opacity: 1;
  pointer-events: auto;
}
</style>
