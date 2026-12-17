<script setup lang="ts">
/**
 * 列表空态（放进 el-table 的 #empty 插槽，配合 useTable 使用）：
 * 有 error 时显示失败原因和「重试」按钮，没有 error 时显示页面原来的空表格文案。
 * 用了 #empty 插槽后，把 el-table 原来的 :empty-text / empty-text 挪到 :text / text 上再删掉。
 *
 *   <el-table v-loading="loading" :data="list">
 *     …
 *     <template #empty><TableEmpty :error="error" :text="emptyText" @retry="load" /></template>
 *   </el-table>
 */
defineProps<{
  error?: string | null
  text: string
}>()

const emit = defineEmits<{
  retry: []
}>()
</script>

<template>
  <span v-if="error" class="empty-state">没取到数据：{{ error }}<el-button link type="primary" class="retry-btn" @click="emit('retry')">重试</el-button></span>
  <span v-else>{{ text }}</span>
</template>

<style scoped>
.empty-state .el-button.retry-btn {
  height: auto;
  margin-left: 4px;
  padding: 0 4px;
  color: var(--lm-accent);
}
</style>
