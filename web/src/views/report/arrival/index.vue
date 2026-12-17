<script setup lang="ts">
import { computed, onActivated, ref } from 'vue'
import { useRouter } from 'vue-router'
import { reportApi } from '@/api/report'
import DateRange from '@/components/DateRange.vue'
import FilterBar from '@/components/FilterBar.vue'
import FilterItem from '@/components/FilterItem.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import UserSelect from '@/components/UserSelect.vue'
import TableEmpty from '@/components/TableEmpty.vue'
import CompanySelect from '@/components/doc/CompanySelect.vue'
import { useColumns } from '@/composables/useColumns'
import { useDict } from '@/composables/useDict'
import { useTable } from '@/composables/useTable'
import { ARRIVAL_STATE, type ArrivalPage, type ArrivalQuery, type ArrivalRow } from '@/types/report'
import type { PageParams } from '@/api/system'
import { formatDate, formatDateRange, formatQty } from '@/utils/format'

/**
 * 采购到货（/purchase-arrival，RFC 023 §18）：已审核采购单每一行到了多少、还差多少。分批入库本来就支持，这一页汇总着看。
 * 待送货 = 订单数 − 净入库 − 冲入 + 冲出（和采购单详情的"未入库"同一个数），默认只看没到齐、还在执行的。
 * 已完成、已结案的单不会再送：标"没到齐已结束"，不算进待送货合计。
 * 不出单价、金额；数据范围同采购单列表。点一行去采购单
 */
const router = useRouter()
const units = useDict('unit')
const cols = useColumns('purchaseArrival', [
  { key: 'company', label: '主体', hidden: true },
  { key: 'orderDate', label: '下单日' },
  { key: 'offset', label: '冲入、冲出' },
  { key: 'deliveryDate', label: '交期' },
  { key: 'expectedDate', label: '预计到货' },
  { key: 'buyer', label: '采购员' },
])
const STATE_OPTIONS = [{ label: '没到齐', value: 'OPEN' }, { label: '到齐或结束', value: 'DONE' }, { label: '全部', value: '' }]

const sums = ref<ArrivalPage['sums']>([])
const dateRange = ref<[string, string] | null>(null)
const supplierName = ref<string | null>(null)
const buyerName = ref<string | null>(null)

const { query, page, size, pageSizes, list, total, loading, error, search, load, exporting, exportFile } = useTable({
  fetch: async (params: PageParams & ArrivalQuery) => {
    const r = await reportApi.purchaseArrival(params)
    sums.value = r.sums
    return r
  },
  query: {
    keyword: '',
    state: 'OPEN' as '' | 'OPEN' | 'DONE',
    supplierId: undefined as string | null | undefined,
    buyerId: undefined as string | null | undefined,
    companyId: undefined as string | null | undefined,
    dateFrom: undefined as string | undefined,
    dateTo: undefined as string | undefined,
  },
  exportUrl: '/api/reports/purchase-arrival/export',
  exportName: '采购到货.xlsx',
  immediate: false,
})

// 第一次进来查；切回来按原来的页码刷新，看完采购单回来不跳回第 1 页
let searched = false
onActivated(() => {
  if (searched) void load()
  else search()
  searched = true
})

/** 按主体筛了，查出来的行都是这个主体的：标签上的名字从行上取 */
const companyText = computed(() => (query.companyId ? (list.value[0]?.companyName ?? '已选') : ''))

function onDateChange(val: [string, string] | null | undefined) {
  dateRange.value = val ?? null
  query.dateFrom = val?.[0]
  query.dateTo = val?.[1]
}

const filtering = computed(() => !!(query.keyword || query.supplierId || query.buyerId || query.companyId || query.dateFrom))
const emptyText = computed(() => {
  if (filtering.value) return '没有符合条件的采购明细：清空筛选再看'
  if (query.state === 'OPEN') return '已审核的采购单都到齐了'
  return '还没有已审核的采购单'
})
const qty = (v: number) => (v ? formatQty(v) : '')
const rowKey = (r: ArrivalRow) => `${r.purchaseOrderId}-${r.materialCode}-${r.colorName ?? ''}-${r.spec ?? ''}`
</script>

<template>
  <div>
    <PageHeader sub="已审核采购单每一行到了多少、还差多少；待送货 = 订单数 − 已入库 − 冲入 + 冲出">
      <template #actions>
        <el-button v-perm="'report:arrival:list'" icon="Download" :loading="exporting" @click="exportFile">导出</el-button>
      </template>
    </PageHeader>

    <FilterBar v-model:keyword="query.keyword" placeholder="采购单号、物料编码、名称、SKU 码" :columns="cols" @search="search">
      <template #left>
        <el-segmented v-model="query.state" :options="STATE_OPTIONS" @change="search" />
      </template>
      <FilterItem label="供应商" :text="query.supplierId ? (supplierName ?? '已选') : ''" @clear="query.supplierId = undefined">
        <SupplierSelect v-model="query.supplierId" v-model:label="supplierName" clearable placeholder="全部供应商" />
      </FilterItem>
      <FilterItem label="采购员" :text="query.buyerId ? (buyerName ?? '已选') : ''" @clear="query.buyerId = undefined">
        <UserSelect v-model="query.buyerId" v-model:label="buyerName" clearable placeholder="全部采购员" />
      </FilterItem>
      <FilterItem label="主体" :text="companyText" @clear="query.companyId = undefined">
        <CompanySelect v-model="query.companyId" clearable placeholder="全部主体" />
      </FilterItem>
      <FilterItem label="下单日期" :text="formatDateRange(dateRange)" @clear="onDateChange(null)">
        <DateRange :model-value="dateRange" @update:model-value="onDateChange" />
      </FilterItem>
    </FilterBar>

    <el-table v-loading="loading" :data="list" :row-key="rowKey" row-class-name="clickable" scrollbar-always-on
      @row-click="(r: ArrivalRow) => router.push(`/purchases/${r.purchaseOrderId}`)">
      <el-table-column label="采购单号" width="150" class-name="code" prop="purchaseNo" fixed="left" />
      <el-table-column v-if="cols.show.orderDate" label="下单日" width="100">
        <template #default="{ row }">{{ formatDate((row as ArrivalRow).orderDate) }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.company" label="主体" prop="companyName" width="120" />
      <el-table-column label="供应商" prop="supplierName" width="130" />
      <el-table-column label="物料" min-width="200">
        <template #default="{ row }">
          <span class="code mat">{{ (row as ArrivalRow).materialCode }}</span>{{ (row as ArrivalRow).materialName }}
        </template>
      </el-table-column>
      <el-table-column label="颜色、规格" width="110">
        <template #default="{ row }">{{ [(row as ArrivalRow).colorName, (row as ArrivalRow).spec].filter(Boolean).join(' · ') || '—' }}</template>
      </el-table-column>
      <el-table-column label="单位" width="60">
        <template #default="{ row }">{{ units.labelOf((row as ArrivalRow).unit) }}</template>
      </el-table-column>
      <el-table-column label="订单数" width="100" class-name="num" align="right">
        <template #default="{ row }">{{ formatQty((row as ArrivalRow).qty) }}</template>
      </el-table-column>
      <el-table-column label="已入库" width="100" class-name="num" align="right">
        <template #default="{ row }">{{ qty((row as ArrivalRow).inQty) || '—' }}</template>
      </el-table-column>
      <template v-if="cols.show.offset">
        <el-table-column label="冲入" width="84" class-name="num" align="right">
          <template #default="{ row }">{{ qty((row as ArrivalRow).offsetIn) }}</template>
        </el-table-column>
        <el-table-column label="冲出" width="84" class-name="num" align="right">
          <template #default="{ row }">{{ qty((row as ArrivalRow).offsetOut) }}</template>
        </el-table-column>
      </template>
      <el-table-column label="待送货" width="100" class-name="num" align="right">
        <template #default="{ row }"><b v-if="(row as ArrivalRow).pendingQty && (row as ArrivalRow).state !== 'ENDED'">{{ formatQty((row as ArrivalRow).pendingQty) }}</b><template v-else>{{ (row as ArrivalRow).pendingQty ? formatQty((row as ArrivalRow).pendingQty) : 0 }}</template></template>
      </el-table-column>
      <el-table-column v-if="cols.show.deliveryDate" label="交期" width="100">
        <template #default="{ row }">{{ (row as ArrivalRow).deliveryDate ? formatDate((row as ArrivalRow).deliveryDate!) : '—' }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.expectedDate" label="预计到货" width="100">
        <template #default="{ row }">{{ (row as ArrivalRow).expectedDate ? formatDate((row as ArrivalRow).expectedDate!) : '—' }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.buyer" label="采购员" prop="buyerName" width="90" />
      <el-table-column label="到货" width="100" fixed="right">
        <template #default="{ row }">
          <StatusTag :tone="ARRIVAL_STATE[(row as ArrivalRow).state].tone">{{ ARRIVAL_STATE[(row as ArrivalRow).state].label }}</StatusTag>
        </template>
      </el-table-column>
      <template #empty><TableEmpty :error="error" :text="emptyText" @retry="load" /></template>
    </el-table>
    <div v-if="!error && sums.length" class="summary">
      <span class="dim">合计（筛出来的全部）</span>
      <span v-for="s in sums" :key="s.unit">
        {{ units.labelOf(s.unit) }}：订单 <b class="num">{{ formatQty(s.qty) }}</b> · 已入库 <b class="num">{{ formatQty(s.inQty) }}</b>
        · 待送货 <b class="num">{{ formatQty(s.pendingQty) }}</b>
      </span>
    </div>
    <el-pagination v-if="!error" v-model:current-page="page" v-model:page-size="size" class="pagination"
      layout="total, sizes, prev, pager, next" :page-sizes="pageSizes" :total="total" />
  </div>
</template>

<style scoped>
/* 模板里编码后面的空格会被去掉，用间距隔开名称 */
.mat {
  margin-right: 6px;
}

.summary {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 16px;
  align-items: center;
  /* 和筛选条、表头对齐（铺满页面的表格两头留 --lm-table-edge） */
  padding: 10px var(--lm-table-edge, 24px) 0;
  font-size: 13px;
}
</style>
