<script setup lang="ts">
import { computed, onActivated, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type TableColumnCtx, type TableInstance } from 'element-plus'
import { contractApi } from '@/api/contract'
import BatchBar from '@/components/BatchBar.vue'
import BatchReasonDialog from '@/components/BatchReasonDialog.vue'
import type { BatchAction } from '@/components/batchBar'
import DateRange from '@/components/DateRange.vue'
import FilterBar from '@/components/FilterBar.vue'
import FilterItem from '@/components/FilterItem.vue'
import StatusTag from '@/components/StatusTag.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import TableEmpty from '@/components/TableEmpty.vue'
import { useColumns } from '@/composables/useColumns'
import { useTable } from '@/composables/useTable'
import { useUserStore } from '@/stores/user'
import { CONTRACT_SOURCE, CONTRACT_STATUS, type ContractRow, type ContractSource, type ContractStatus } from '@/types/contract'
import { formatDate, formatDateRange, formatDateTime, formatMoney } from '@/utils/format'
import { download } from '@/utils/request'
import { canVoidContractRow, contractDownloadName } from './contractBatch'

/**
 * 合同列表（RFC 020）：资料 › 合同的「合同」页签；供应商详情的「合同」页签也用它（传 supplierId，不显示供应商筛选和列）。
 *
 *   <ContractList />
 *   <ContractList :supplier-id="id" compact />
 */
const props = defineProps<{ supplierId?: string; compact?: boolean }>()

const router = useRouter()
const user = useUserStore()
const canEdit = computed(() => user.hasPerm('contract:contract:edit'))
const tableRef = ref<TableInstance>()
const batchRef = ref<{ run: (action: BatchAction<ContractRow>) => Promise<void> }>()
const selected = ref<ContractRow[]>([])
const voidVisible = ref(false)
const downloadingId = ref<string | null>(null)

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

const { query, page, size, pageSizes, list, total, loading, error, load, search } = useTable({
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

function onRowClick(row: ContractRow, column: TableColumnCtx<ContractRow> | null) {
  if (column?.type === 'selection' || column?.label === '操作') return
  void router.push(`/contracts/${row.id}`)
}

async function downloadFile(row: ContractRow) {
  if (!row.fileUrl || downloadingId.value) return
  downloadingId.value = row.id
  try {
    await download(row.fileUrl, undefined, contractDownloadName(row))
  } finally {
    downloadingId.value = null
  }
}

const voidableCount = computed(() => selected.value.filter(canVoidContractRow).length)
const voidSkippedCount = computed(() => selected.value.length - voidableCount.value)
const voidDesc = computed(() =>
  `作废后合同失效，需要重出请到原单据重新生成。${voidSkippedCount.value ? `另外 ${voidSkippedCount.value} 份已作废，跳过。` : ''}`,
)

function openBatchVoid() {
  if (!voidableCount.value) {
    ElMessage.warning('选中的合同均已作废')
    return
  }
  voidVisible.value = true
}

function confirmBatchVoid(reason: string) {
  void batchRef.value?.run({
    label: '作废',
    perm: 'contract:contract:edit',
    can: canVoidContractRow,
    skipConfirm: true,
    run: (r, o) => contractApi.void(r.id, { version: r.version, reason }, { ...o, companyId: r.companyId }),
  })
}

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

    <el-table
      ref="tableRef"
      v-loading="loading"
      :data="list"
      row-key="id"
      row-class-name="clickable"
      scrollbar-always-on
      @selection-change="(rows: ContractRow[]) => (selected = rows)"
      @row-click="onRowClick"
    >
      <el-table-column v-if="canEdit" type="selection" width="40" fixed="left" reserve-selection :selectable="canVoidContractRow" />
      <el-table-column label="合同编号" prop="no" width="150" fixed="left" class-name="code" />
      <el-table-column label="类型" width="96">
        <template #default="{ row }">{{ CONTRACT_SOURCE[(row as ContractRow).sourceType].label }}</template>
      </el-table-column>
      <el-table-column v-if="!supplierId" label="乙方" prop="supplierName" min-width="140" />
      <el-table-column label="来源单据" prop="sourceNo" width="150" class-name="code" />
      <el-table-column v-if="cols.show.company" label="甲方（主体）" prop="companyName" width="130" />
      <el-table-column v-if="cols.show.template" label="模板" width="150">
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
      <el-table-column label="状态" width="104">
        <template #default="{ row }">
          <StatusTag :tone="CONTRACT_STATUS[(row as ContractRow).status].tone">{{ CONTRACT_STATUS[(row as ContractRow).status].label }}</StatusTag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="90" align="right" fixed="right" :show-overflow-tooltip="false">
        <template #default="{ row }">
          <el-button
            v-if="(row as ContractRow).fileUrl"
            link
            type="primary"
            :loading="downloadingId === (row as ContractRow).id"
            :disabled="downloadingId !== null && downloadingId !== (row as ContractRow).id"
            @click.stop="downloadFile(row as ContractRow)"
          >
            下载
          </el-button>
          <span v-else class="dim">—</span>
        </template>
      </el-table-column>
      <template #empty><TableEmpty :error="error" :text="emptyText" @retry="load" /></template>
    </el-table>

    <el-pagination v-if="!error" v-model:current-page="page" v-model:page-size="size" class="pagination" layout="total, sizes, prev, pager, next"
      :page-sizes="pageSizes" :total="total" />

    <BatchBar
      v-if="canEdit"
      ref="batchRef"
      :rows="selected"
      :table="tableRef"
      unit="份"
      :row-name="(r: ContractRow) => r.no"
      @done="load"
    >
      <template #default="{ running }">
        <el-button size="small" :disabled="running" @click="openBatchVoid">作废</el-button>
      </template>
    </BatchBar>

    <BatchReasonDialog
      v-model="voidVisible"
      :draft-identity="selected.filter(canVoidContractRow).map((r) => r.id).sort().join(',')"
      :title="`作废 ${voidableCount} 份合同`"
      :description="voidDesc"
      label="作废原因"
      placeholder="为什么作废，如：数量改了要重出"
      confirm-text="作废"
      @confirm="confirmBatchVoid"
    />
  </div>
</template>

<style scoped>
.small {
  font-size: 11.5px;
}
</style>
