<script setup lang="ts">
import { computed, onActivated, ref } from 'vue'
import { useRouter } from 'vue-router'
import { contractApi } from '@/api/contract'
import DateRange from '@/components/DateRange.vue'
import FilterBar from '@/components/FilterBar.vue'
import FilterItem from '@/components/FilterItem.vue'
import StatusTag from '@/components/StatusTag.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import { useColumns } from '@/composables/useColumns'
import { useTable } from '@/composables/useTable'
import { useUserStore } from '@/stores/user'
import { CONTRACT_SOURCE, CONTRACT_STATUS, type ContractRow, type ContractSource, type ContractStatus } from '@/types/contract'
import { formatDate, formatDateRange, formatDateTime, formatMoney } from '@/utils/format'

/**
 * 合同列表（RFC 020）：资料 › 合同的「合同」页签；供应商详情的「合同」页签也用它（传 supplierId，不显示供应商筛选和列）。
 *
 *   <ContractList />
 *   <ContractList :supplier-id="id" compact />
 */
const props = defineProps<{ supplierId?: string; compact?: boolean }>()

const router = useRouter()
const user = useUserStore()

const cols = useColumns(props.compact ? 'supplier-contracts' : 'contracts', [
  { key: 'company', label: '甲方（主体）' },
  { key: 'template', label: '模板' },
  { key: 'amount', label: '金额' },
  { key: 'signDate', label: '签订日期' },
  { key: 'signedDate', label: '签回日期', hidden: true },
  { key: 'created', label: '生成', hidden: true },
])
const STATUSES: ContractStatus[] = ['WAIT_SIGN', 'SIGNED', 'VOIDED']
const supplierName = ref<string | null>(null)
const period = ref<[string, string] | null>(null)

const { query, page, size, pageSizes, list, total, loading, load, search } = useTable({
  normalize: ({ statusTab, ...rest }) => ({ ...rest, status: statusTab ? [statusTab] : undefined }),
  fetch: contractApi.page,
  query: {
    keyword: '',
    statusTab: '' as ContractStatus | '',
    sourceType: undefined as ContractSource | undefined,
    supplierId: props.supplierId as string | null | undefined,
    dateFrom: undefined as string | undefined,
    dateTo: undefined as string | undefined,
    mine: false,
  },
})

function onPeriod(val: [string, string] | null | undefined) {
  period.value = val ?? null
  query.dateFrom = val?.[0]
  query.dateTo = val?.[1]
}

const STATUS_OPTIONS = computed(() => [
  { label: '全部', value: '' },
  ...STATUSES.map((s) => ({ label: CONTRACT_STATUS[s].label, value: s })),
])

const filtered = computed(() => !!(query.keyword.trim() || query.statusTab || query.sourceType || (!props.supplierId && query.supplierId) || query.dateFrom))
const emptyText = computed(() => {
  if (filtered.value) return '没有符合条件的合同：换个状态，或者清空筛选'
  if (props.supplierId) return '还没给这家出过合同'
  if (query.mine) return '还没有你生成的合同，切到「全部」看所有人的'
  return '还没有合同：在已审核的采购单、外发加工单、成品采购单上点「生成合同」'
})

let activated = false
onActivated(() => {
  if (activated) void load()
  activated = true
})

defineExpose({ reload: load })
</script>

<template>
  <div>
    <FilterBar v-model:keyword="query.keyword" :placeholder="supplierId ? '合同编号、单号' : '合同编号、单号、供应商'" :columns="cols" @search="search">
      <template #left>
        <el-segmented v-model="query.statusTab" :options="STATUS_OPTIONS" @change="search" />
      </template>
      <FilterItem label="类型" :text="query.sourceType ? CONTRACT_SOURCE[query.sourceType].label : ''" @clear="query.sourceType = undefined">
        <el-select v-model="query.sourceType" filterable clearable placeholder="全部类型">
          <el-option v-for="(v, k) in CONTRACT_SOURCE" :key="k" :label="v.label" :value="k" />
        </el-select>
      </FilterItem>
      <FilterItem v-if="!supplierId" label="供应商" :text="query.supplierId ? (supplierName ?? '已选') : ''" @clear="query.supplierId = undefined">
        <SupplierSelect v-model="query.supplierId" v-model:label="supplierName" clearable placeholder="全部供应商、加工厂" />
      </FilterItem>
      <FilterItem label="签订日期" :text="formatDateRange(period)" @clear="onPeriod(null)">
        <DateRange :model-value="period" @update:model-value="onPeriod" />
      </FilterItem>
      <template v-if="!supplierId" #right>
        <el-segmented v-if="user.canSeeAll" v-model="query.mine" :options="[{ label: '我的', value: true }, { label: '全部', value: false }]" @change="search" />
      </template>
    </FilterBar>

    <el-table v-loading="loading" :data="list" row-key="id" row-class-name="clickable" scrollbar-always-on :empty-text="emptyText"
      @row-click="(row: ContractRow) => router.push(`/contracts/${row.id}`)">
      <el-table-column label="合同编号" prop="no" width="150" fixed="left" class-name="code" />
      <el-table-column label="类型" width="96">
        <template #default="{ row }">{{ CONTRACT_SOURCE[(row as ContractRow).sourceType].label }}</template>
      </el-table-column>
      <el-table-column v-if="!supplierId" label="乙方" prop="supplierName" min-width="140" />
      <el-table-column label="来源单据" prop="sourceNo" width="150" class-name="code" />
      <el-table-column v-if="cols.show.company" label="甲方（主体）" prop="companyName" width="130" />
      <el-table-column v-if="cols.show.template" label="模板" min-width="150">
        <template #default="{ row }">{{ (row as ContractRow).templateName }} <span class="dim">V{{ (row as ContractRow).templateVersionNo }}</span></template>
      </el-table-column>
      <el-table-column v-if="cols.show.amount" label="金额" width="120" class-name="num" align="right">
        <template #default="{ row }">{{ (row as ContractRow).amount == null ? '—' : formatMoney((row as ContractRow).amount) }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.signDate" label="签订日期" width="110" class-name="num">
        <template #default="{ row }">{{ formatDate((row as ContractRow).signDate) }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.signedDate" label="签回日期" width="110" class-name="num">
        <template #default="{ row }">{{ (row as ContractRow).signedDate ? formatDate((row as ContractRow).signedDate) : '—' }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.created" label="生成" width="190">
        <template #default="{ row }">{{ (row as ContractRow).createByName ?? '—' }} <span class="dim small">{{ formatDateTime((row as ContractRow).createTime) }}</span></template>
      </el-table-column>
      <el-table-column label="状态" width="104" fixed="right">
        <template #default="{ row }">
          <StatusTag :tone="CONTRACT_STATUS[(row as ContractRow).status].tone">{{ CONTRACT_STATUS[(row as ContractRow).status].label }}</StatusTag>
        </template>
      </el-table-column>
    </el-table>

    <el-pagination v-model:current-page="page" v-model:page-size="size" class="pagination" layout="total, sizes, prev, pager, next"
      :page-sizes="pageSizes" :total="total" />
  </div>
</template>

<style scoped>
.small {
  font-size: 11.5px;
}
</style>
