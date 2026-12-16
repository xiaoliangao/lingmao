<script setup lang="ts">
import { reactive, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'

/**
 * 批量操作前填写一次原因的小对话框（批量驳回、批量淘汰共用）。
 * 对话框内写明本次操作张数/件数、跳过数量与后果，点确定后直接交给 BatchBar.run（skipConfirm: true），不重复确认。
 */
const visible = defineModel<boolean>({ required: true })

const props = withDefaults(
  defineProps<{
    title: string
    description: string
    label?: string
    placeholder?: string
    confirmText?: string
    danger?: boolean
    maxlength?: number
    /** 同一路由下对不同勾选行集合打开时传身份，避免把上一批的原因草稿带到下一批 */
    draftIdentity?: string | null
  }>(),
  {
    label: '原因',
    placeholder: '请填写原因',
    confirmText: '确定',
    danger: true,
    maxlength: 200,
  },
)

const emit = defineEmits<{
  confirm: [reason: string]
}>()

const form = reactive({ reason: '' })
const guard = useUnsavedChanges(form, visible, {
  identity: () => props.draftIdentity || null,
})

watch(visible, (open) => {
  if (open) {
    form.reason = ''
    guard.markSaved()
  }
})

function submit() {
  const value = form.reason.trim()
  if (!value) {
    ElMessage.warning(`请填写${props.label}`)
    return
  }
  guard.markSaved()
  visible.value = false
  emit('confirm', value)
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="title"
    width="min(460px, 94vw)"
    append-to-body
    :before-close="guard.beforeClose"
  >
    <p class="desc">{{ description }}</p>
    <el-form label-position="top" @submit.prevent="submit">
      <el-form-item :label="label" required>
        <el-input
          v-model="form.reason"
          type="textarea"
          :rows="3"
          :maxlength="maxlength"
          show-word-limit
          :placeholder="placeholder"
        />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button :type="danger ? 'danger' : 'primary'" :disabled="!form.reason.trim()" @click="submit">
        {{ confirmText }}
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.desc {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--lm-muted);
}
</style>
