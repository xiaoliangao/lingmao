<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import PageHeader from '@/components/PageHeader.vue'
import { useUserStore } from '@/stores/user'
import ContractList from './ContractList.vue'
import TemplateList from './TemplateList.vue'

/**
 * 资料 › 合同（/contracts，RFC 020，PRD §6.11）：
 * - 「合同」：从采购单、生产单生成的，筛状态、类型、供应商、签订日期；点行进详情
 * - 「模板」：甲方的 Excel 合同模板，导入、更新出新版本、停用；下面列能用的占位符（?tab=templates 直接打开）
 */
const route = useRoute()
const user = useUserStore()
const canEditTemplate = computed(() => user.hasPerm('contract:template:edit'))

type Tab = 'contracts' | 'templates'
const pickTab = (value: unknown): Tab => (value === 'templates' ? 'templates' : 'contracts')
const tab = ref<Tab>(pickTab(route.query.tab))
watch(
  () => route.query.tab,
  (value) => {
    if (route.path !== '/contracts' || value === undefined) return
    tab.value = pickTab(value)
  },
)

const templatesRef = ref<InstanceType<typeof TemplateList>>()
</script>

<template>
  <div>
    <PageHeader sub="审核过的采购单、生产单生成合同，下载 Excel 盖章，签回件传回来归档">
      <template #actions>
        <el-button v-if="tab === 'templates' && canEditTemplate" type="primary" icon="Upload" @click="templatesRef?.openImport()">导入模板</el-button>
      </template>
    </PageHeader>

    <el-tabs v-model="tab" class="tabs">
      <el-tab-pane label="合同" name="contracts" />
      <el-tab-pane label="模板" name="templates" />
    </el-tabs>

    <ContractList v-show="tab === 'contracts'" />
    <TemplateList v-if="tab === 'templates'" ref="templatesRef" />
  </div>
</template>

<style scoped>
/* 页签条接在页头下面（同质检） */
.tabs > :deep(.el-tabs__header) {
  margin: 0;
  padding: 0 var(--lm-table-edge, 24px);
  background: var(--lm-paper);
}

.tabs > :deep(.el-tabs__header .el-tabs__nav-wrap::after) {
  height: 1px;
  background: var(--lm-line-soft);
}
</style>
