<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { contractApi } from '@/api/contract'
import StatusTag from '@/components/StatusTag.vue'
import { useUserStore } from '@/stores/user'
import { CONTRACT_STATUS, type ContractRow, type ContractSource } from '@/types/contract'
import ContractGenDialog from './ContractGenDialog.vue'

/**
 * 采购单、生产单详情右边的「合同」块（RFC 020）：这张单出过的合同（作废的划掉），审核以后能「生成合同」。
 * 没有看合同权限的整块不出。
 *
 *   <DocContracts source-type="PURCHASE_ORDER" :source-id="id" :doc-no="detail.no" :doc-status="detail.status" :company-id="detail.companyId" />
 */
const props = defineProps<{ sourceType: ContractSource; sourceId: string; docNo: string; docStatus: string; companyId: string }>()
const user = useUserStore()

const APPROVED = ['APPROVED', 'RUNNING', 'DONE', 'CLOSED']
const priceVisible = computed(() => user.hasPerm(props.sourceType === 'PURCHASE_ORDER' ? 'techpack:cost:query' : 'production:price:query'))
const visible = computed(() => user.hasPerm('contract:contract:list'))
const rows = ref<ContractRow[]>([])
const genVisible = ref(false)
const hasLive = computed(() => rows.value.some((r) => r.status !== 'VOIDED'))
const canGen = computed(() => user.hasPerm('contract:contract:edit') && priceVisible.value && APPROVED.includes(props.docStatus) && !hasLive.value)

async function load() {
  if (!visible.value) return
  rows.value = await contractApi.ofSource(props.sourceType, props.sourceId)
}
onMounted(load)
watch(() => props.docStatus, load)
defineExpose({ reload: load })
</script>

<template>
  <section v-if="visible" class="panel">
    <div class="panel-head">
      合同
      <el-button v-if="canGen" link type="primary" class="gen" @click="genVisible = true">生成合同</el-button>
    </div>
    <div class="panel-body">
      <div v-for="c in rows" :key="c.id" class="row" :class="{ off: c.status === 'VOIDED' }">
        <router-link class="link code" :to="`/contracts/${c.id}`">{{ c.no }}</router-link>
        <StatusTag :tone="CONTRACT_STATUS[c.status].tone">{{ CONTRACT_STATUS[c.status].label }}</StatusTag>
        <span class="dim">V{{ c.templateVersionNo }}</span>
      </div>
      <span v-if="!rows.length" class="dim small">{{ APPROVED.includes(docStatus) ? '还没出合同' : '审核以后能生成合同' }}</span>
    </div>
    <ContractGenDialog v-model="genVisible" :source-type="sourceType" :source-id="sourceId" :doc-no="docNo" :company-id="companyId" @created="load" />
  </section>
</template>

<style scoped>
.panel-head {
  display: flex;
  align-items: center;
}

.gen {
  margin-left: auto;
}

.row {
  display: flex;
  gap: 8px;
  align-items: center;
  line-height: 2;
}

.off .code {
  text-decoration: line-through;
}

.small {
  font-size: 11.5px;
}
</style>
