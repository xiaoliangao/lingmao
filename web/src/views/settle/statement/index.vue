<script setup lang="ts">
import { computed, h, onActivated, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules, type TableColumnCtx, type TableInstance } from 'element-plus'
import { statementApi } from '@/api/settle'
import BatchBar from '@/components/BatchBar.vue'
import BatchReasonDialog from '@/components/BatchReasonDialog.vue'
import type { BatchAction, BatchResult } from '@/components/batchBar'
import DateRange from '@/components/DateRange.vue'
import FilterBar from '@/components/FilterBar.vue'
import FilterItem from '@/components/FilterItem.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import TableEmpty from '@/components/TableEmpty.vue'
import CompanySelect from '@/components/doc/CompanySelect.vue'
import { useColumns } from '@/composables/useColumns'
import { useLatestRequest } from '@/composables/useLatestRequest'
import { useTable } from '@/composables/useTable'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { useUserStore } from '@/stores/user'
import { STATEMENT_STATUS, type PendingMonth, type PendingStatementRow, type StatementRow, type StatementStatus } from '@/types/settle'
import { businessToday } from '@/utils/businessDate'
import { formatDate, formatDateRange, formatDateTime, formatMoney } from '@/utils/format'
import { isExpectedError } from '@/utils/request'
import { canStatementRowAction } from '../settleHelpers'

/**
 * 供应商对账（/statements，RFC 019 §5.1，甲方 11-27 答 Q68）：
 * - 「对账单」：已生成的，筛状态、供应商、期间；点行进详情
 * - 「待对账」：按主体 × 供应商 × 月份列出还没进对账单的入库、退货、回货、扣款，点「生成对账单」
 * - 页头「生成对账单」：自己选主体、供应商、期间（默认上个月）
 */
const router = useRouter()
const user = useUserStore()
const canEdit = computed(() => user.hasPerm('settle:statement:edit'))

const view = ref<'list' | 'pending'>('list')

// ---------- 对账单 ----------
const cols = useColumns('statements', [
  { key: 'company', label: '主体' },
  { key: 'period', label: '期间' },
  { key: 'total', label: '货款' },
  { key: 'deduct', label: '扣款' },
  { key: 'payable', label: '实付' },
  { key: 'compare', label: '比对' },
  { key: 'items', label: '行数', hidden: true },
  { key: 'created', label: '制单', hidden: true },
  { key: 'remark', label: '备注', hidden: true },
])
const STATUSES: StatementStatus[] = ['DRAFT', 'SENT', 'CONFIRMED', 'VOIDED']
const companyName = ref<string | null>(null)
const partnerName = ref<string | null>(null)
const period = ref<[string, string] | null>(null)
const listTableRef = ref<TableInstance>()
const listBatchRef = ref<{ run: (action: BatchAction<StatementRow>) => Promise<void> }>()
const selectedList = ref<StatementRow[]>([])
const voidDialogVisible = ref(false)

const { query, page, size, pageSizes, list, total, loading, error, load, search } = useTable({
  normalize: ({ statusTab, companyId, ...rest }) => ({
    ...rest,
    companyId: companyId || undefined,
    status: statusTab ? [statusTab] : undefined,
  }),
  fetch: statementApi.page,
  query: {
    keyword: '',
    statusTab: '' as StatementStatus | '',
    companyId: undefined as string | null | undefined,
    partnerId: undefined as string | null | undefined,
    periodFrom: undefined as string | undefined,
    periodTo: undefined as string | undefined,
    mine: false,
  },
})

function onPeriod(val: [string, string] | null | undefined) {
  period.value = val ?? null
  query.periodFrom = val?.[0]
  query.periodTo = val?.[1]
}

const filtered = computed(() => !!(query.keyword.trim() || query.statusTab || query.companyId || query.partnerId || query.periodFrom))
const emptyText = computed(() => {
  if (filtered.value) return '没有符合条件的对账单：换个状态，或者清空筛选'
  if (query.mine) return '还没有你生成的对账单，切到「全部」看所有人的'
  return '还没有对账单：到「待对账」挑一家点「生成对账单」'
})

function onListRowClick(row: StatementRow, column: TableColumnCtx<StatementRow> | null) {
  if (column?.type !== 'selection') void router.push(`/statements/${row.id}`)
}

const listBatchActions: BatchAction<StatementRow>[] = [
  {
    label: '发送',
    perm: 'settle:statement:edit',
    can: (r) => canStatementRowAction(r, 'send'),
    confirm: '发送后明细不能再改，对方有异议可撤回再改。',
    run: (r, o) => statementApi.act(r.id, 'send', { version: r.version }, { ...o, companyId: r.companyId }),
  },
  {
    label: '撤回',
    perm: 'settle:statement:edit',
    can: (r) => canStatementRowAction(r, 'withdraw'),
    confirm: '撤回到草稿，可以继续刷新、移出或加扣款。',
    run: (r, o) => statementApi.act(r.id, 'withdraw', { version: r.version }, { ...o, companyId: r.companyId }),
  },
]

const voidableCount = computed(() => selectedList.value.filter((r) => canStatementRowAction(r, 'void')).length)
const voidSkippedCount = computed(() => selectedList.value.length - voidableCount.value)
const voidDesc = computed(() =>
  `作废后里面的单据、扣款回到「待对账」，可重新生成。${voidSkippedCount.value ? `另外 ${voidSkippedCount.value} 张不是草稿，跳过。` : ''}`,
)

function openBatchVoid() {
  if (!voidableCount.value) {
    ElMessage.warning('选中的对账单现在都不能作废（只有草稿能作废）')
    return
  }
  voidDialogVisible.value = true
}

function confirmBatchVoid(reason: string) {
  void listBatchRef.value?.run({
    label: '作废',
    perm: 'settle:statement:edit',
    can: (r) => canStatementRowAction(r, 'void'),
    skipConfirm: true,
    run: (r, o) => statementApi.act(r.id, 'void', { version: r.version, reason }, { ...o, companyId: r.companyId }),
  })
}

function onListBatchDone() {
  void load()
  void loadPending()
}

const compareText = (row: StatementRow) => {
  if (row.theirAmount == null) return '—'
  return row.diffCount ? `${row.diffCount} 处不一致` : '全部一致'
}

// ---------- 待对账 ----------
const pendingCompanyName = ref<string | null>(null)
const pendingPartnerName = ref<string | null>(null)
const pendingTableRef = ref<TableInstance>()
const selectedPending = ref<PendingStatementRow[]>([])
const pendingMonths = ref<PendingMonth[]>([])
const pendingMonthsReader = useLatestRequest()

const {
  query: pendingFilter,
  page: pendingPage,
  size: pendingSize,
  pageSizes: pendingPageSizes,
  list: pending,
  total: pendingTotal,
  loading: pendingLoading,
  error: pendingError,
  load: loadPendingPage,
  search: searchPendingPage,
} = useTable({
  immediate: false,
  normalize: ({ companyId, ...rest }) => ({
    ...rest,
    companyId: companyId || undefined,
  }),
  fetch: statementApi.pending,
  query: {
    companyId: undefined as string | null | undefined,
    partnerId: undefined as string | null | undefined,
    month: '',
  },
})

function clearPendingSelection() {
  pendingTableRef.value?.clearSelection()
  selectedPending.value = []
}

// 勾选只管当前页；保留勾选列 reserve-selection 以便批量部分失败刷新本页时留住勾，翻页或改条数时清勾
watch([pendingPage, pendingSize], clearPendingSelection, { flush: 'sync' })

const pendingFiltered = computed(() => !!(pendingFilter.partnerId || pendingFilter.companyId || pendingFilter.month))
const pendingEmptyText = computed(() =>
  pendingFiltered.value ? '没有符合条件的待对账记录' : '入库、退货、回货、扣款都已经进了对账单',
)

const pendingBatchActions: BatchAction<PendingStatementRow>[] = [
  {
    label: '生成对账单',
    perm: 'settle:statement:edit',
    confirm: '将按所选供应商和月份分别生成对账单草稿，生成后停留在当前页。',
    silentSuccess: true,
    run: (r, o) =>
      statementApi.create(
        { companyId: r.companyId, partnerId: r.partnerId, periodStart: r.periodStart, periodEnd: r.periodEnd },
        o,
      ),
  },
]

function onPendingBatchDone(result: BatchResult<PendingStatementRow>) {
  if (result.succeeded.length > 0) {
    ElMessage.success({
      message: h('span', [
        `已生成 ${result.succeeded.length} 张对账单，`,
        h(
          'a',
          {
            href: '#',
            class: 'statement-toast-link',
            onClick: (ev: Event) => {
              ev.preventDefault()
              switchView('list')
            },
          },
          '前往对账单列表',
        ),
      ]),
      duration: 6000,
    })
  }
  refreshPending()
}

async function loadPending() {
  await loadPendingPage()
}

async function loadPendingMonths() {
  const read = pendingMonthsReader.begin()
  try {
    const rows = await read.run(() =>
      statementApi.pendingMonths({
        companyId: pendingFilter.companyId || undefined,
        partnerId: pendingFilter.partnerId || undefined,
      }),
    )
    if (read.current()) pendingMonths.value = rows
  } catch (e) {
    if (!read.current() || isExpectedError(e)) return
    throw e
  }
}

function refreshPending() {
  void loadPending()
  void loadPendingMonths()
}

function searchPending() {
  clearPendingSelection()
  searchPendingPage()
}

// 主体或供应商变化时同步月份下拉（月份本身不缩小下拉选项）
watch(
  () => [pendingFilter.companyId || '', pendingFilter.partnerId || ''],
  () => {
    if (view.value === 'pending') void loadPendingMonths()
  },
)

function switchView(v: 'list' | 'pending') {
  listTableRef.value?.clearSelection()
  selectedList.value = []
  clearPendingSelection()
  view.value = v
  if (v === 'pending') refreshPending()
  else void load()
}

let activated = false
onActivated(() => {
  if (!activated) {
    activated = true
    void loadPending()
    return
  }
  if (view.value === 'pending') refreshPending()
  else void load()
})

const VIEW_OPTIONS = computed(() => [
  { label: '对账单', value: 'list' },
  { label: pendingTotal.value ? `待对账 ${pendingTotal.value}` : '待对账', value: 'pending' },
])

// ---------- 生成 ----------
const visible = ref(false)
const formRef = ref<FormInstance>()
const form = reactive({
  companyId: null as string | null,
  partnerId: null as string | null,
  partnerName: null as string | null,
  period: null as [string, string] | null,
  remark: '',
})
const guard = useUnsavedChanges(form, visible)
const creating = ref(false)
const rules: FormRules = {
  companyId: [{ required: true, message: '请选主体', trigger: 'change' }],
  partnerId: [{ required: true, message: '请选供应商或加工厂', trigger: 'change' }],
  period: [{ required: true, message: '请选期间', trigger: 'change' }],
}

/** 上个月 1 号到月底（东八区的业务日） */
function lastMonth(): [string, string] {
  const [y, m] = businessToday().split('-').map(Number) as [number, number]
  const year = m === 1 ? y - 1 : y
  const month = m === 1 ? 12 : m - 1
  const end = new Date(Date.UTC(year, month, 0)).getUTCDate()
  const mm = String(month).padStart(2, '0')
  return [`${year}-${mm}-01`, `${year}-${mm}-${String(end).padStart(2, '0')}`]
}

function openCreate(row?: PendingStatementRow) {
  Object.assign(form, row
    ? { companyId: row.companyId, partnerId: row.partnerId, partnerName: row.partnerName, period: [row.periodStart, row.periodEnd], remark: '' }
    : { companyId: user.defaultCompanyId, partnerId: null, partnerName: null, period: lastMonth(), remark: '' })
  guard.markSaved()
  visible.value = true
}

async function create() {
  await formRef.value?.validate()
  if (!form.companyId || !form.partnerId || !form.period) return
  creating.value = true
  try {
    const created = await statementApi.create({
      companyId: form.companyId, partnerId: form.partnerId, periodStart: form.period[0], periodEnd: form.period[1],
      remark: form.remark.trim() || null,
    })
    ElMessage.success(`生成了 ${created.no}，${created.added} 行`)
    guard.markSaved()
    visible.value = false
    await router.push(`/statements/${created.id}`)
  } finally {
    creating.value = false
  }
}

/** 待对账一行直接生成：不弹框。生成中的那一行按钮转圈，连点不会建两张 */
const creatingRow = ref<PendingStatementRow | null>(null)
async function createFrom(row: PendingStatementRow) {
  if (creatingRow.value) return
  creatingRow.value = row
  try {
    const created = await statementApi.create({ companyId: row.companyId, partnerId: row.partnerId, periodStart: row.periodStart, periodEnd: row.periodEnd })
    pendingTableRef.value?.toggleRowSelection(row, false)
    ElMessage.success(`生成了 ${created.no}，${created.added} 行`)
    await router.push(`/statements/${created.id}`)
  } finally {
    creatingRow.value = null
  }
}
</script>

<template>
  <div>
    <PageHeader sub="按月拉出每家的入库、退货、回货和扣款，导出发给对方核对，传回对方的 Excel 自动比对">
      <template #actions>
        <el-button v-if="canEdit" type="primary" icon="Plus" @click="openCreate()">生成对账单</el-button>
      </template>
    </PageHeader>

    <template v-if="view === 'list'">
      <FilterBar v-model:keyword="query.keyword" placeholder="对账单号、供应商" :columns="cols" @search="search">
        <template #left>
          <el-segmented :model-value="view" :options="VIEW_OPTIONS" @change="switchView($event as 'list' | 'pending')" />
        </template>
        <FilterItem label="状态" :text="query.statusTab ? STATEMENT_STATUS[query.statusTab].label : ''" @clear="query.statusTab = ''">
          <el-select v-model="query.statusTab" filterable clearable placeholder="全部状态" value-on-clear="">
            <el-option v-for="st in STATUSES" :key="st" :label="STATEMENT_STATUS[st].label" :value="st" />
          </el-select>
        </FilterItem>
        <FilterItem label="主体" :text="query.companyId ? (companyName ?? '已选') : ''" @clear="query.companyId = undefined">
          <CompanySelect v-model="query.companyId" v-model:label="companyName" clearable placeholder="全部主体" />
        </FilterItem>
        <FilterItem label="供应商" :text="query.partnerId ? (partnerName ?? '已选') : ''" @clear="query.partnerId = undefined">
          <SupplierSelect v-model="query.partnerId" v-model:label="partnerName" clearable placeholder="全部供应商、加工厂" />
        </FilterItem>
        <FilterItem label="期间" :text="formatDateRange(period)" @clear="onPeriod(null)">
          <DateRange :model-value="period" @update:model-value="onPeriod" />
        </FilterItem>
        <template #right>
          <el-segmented v-if="user.canSeeAll" v-model="query.mine" :options="[{ label: '我的', value: true }, { label: '全部', value: false }]" @change="search" />
        </template>
      </FilterBar>

      <el-table ref="listTableRef" v-loading="loading" :data="list" row-key="id" row-class-name="clickable" scrollbar-always-on
        @selection-change="(rows: StatementRow[]) => (selectedList = rows)"
        @row-click="onListRowClick">
        <el-table-column v-if="canEdit" type="selection" width="40" fixed="left" reserve-selection />
        <el-table-column label="单号" prop="no" width="150" fixed="left" class-name="code" />
        <el-table-column label="供应商" min-width="150">
          <template #default="{ row }">{{ (row as StatementRow).partnerName }}</template>
        </el-table-column>
        <el-table-column v-if="cols.show.company" label="主体" prop="companyName" width="120" />
        <el-table-column v-if="cols.show.period" label="期间" width="200" class-name="num">
          <template #default="{ row }">{{ formatDate(row.periodStart) }} ~ {{ formatDate(row.periodEnd) }}</template>
        </el-table-column>
        <el-table-column v-if="cols.show.total" label="货款" width="120" class-name="num" align="right">
          <template #default="{ row }">{{ formatMoney(row.totalAmount) }}</template>
        </el-table-column>
        <el-table-column v-if="cols.show.deduct" label="扣款" width="110" class-name="num" align="right">
          <template #default="{ row }">{{ row.deductAmount ? formatMoney(row.deductAmount) : '—' }}</template>
        </el-table-column>
        <el-table-column v-if="cols.show.payable" label="实付" width="120" class-name="num" align="right">
          <template #default="{ row }"><b>{{ formatMoney(row.payableAmount) }}</b></template>
        </el-table-column>
        <el-table-column v-if="cols.show.compare" label="比对" width="120">
          <template #default="{ row }">
            <StatusTag v-if="(row as StatementRow).diffCount" tone="danger">{{ compareText(row as StatementRow) }}</StatusTag>
            <span v-else :class="{ dim: (row as StatementRow).theirAmount == null }">{{ compareText(row as StatementRow) }}</span>
          </template>
        </el-table-column>
        <el-table-column v-if="cols.show.items" label="行数" prop="itemCount" width="70" class-name="num" align="right" />
        <el-table-column v-if="cols.show.created" label="制单" width="190">
          <template #default="{ row }">{{ row.creatorName ?? '—' }} <span class="dim small">{{ formatDateTime(row.createTime) }}</span></template>
        </el-table-column>
        <el-table-column v-if="cols.show.remark" label="备注" width="140">
          <template #default="{ row }">{{ row.remark || '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="112" fixed="right">
          <template #default="{ row }">
            <StatusTag :tone="STATEMENT_STATUS[(row as StatementRow).status].tone">{{ STATEMENT_STATUS[(row as StatementRow).status].label }}</StatusTag>
          </template>
        </el-table-column>
        <template #empty><TableEmpty :error="error" :text="emptyText" @retry="load" /></template>
      </el-table>

      <el-pagination v-if="!error" v-model:current-page="page" v-model:page-size="size" class="pagination" layout="total, sizes, prev, pager, next"
        :page-sizes="pageSizes" :total="total" />

      <BatchBar
        v-if="canEdit"
        ref="listBatchRef"
        :rows="selectedList"
        :table="listTableRef"
        :actions="listBatchActions"
        unit="张"
        :row-name="(r: StatementRow) => r.no"
        @done="onListBatchDone"
      >
        <template #default="{ running }">
          <el-button size="small" :disabled="running" @click="openBatchVoid">作废</el-button>
        </template>
      </BatchBar>

      <BatchReasonDialog
        v-model="voidDialogVisible"
        :draft-identity="selectedList.filter((r) => canStatementRowAction(r, 'void')).map((r) => r.id).sort().join(',')"
        :title="`作废 ${voidableCount} 张对账单`"
        :description="voidDesc"
        label="作废原因"
        placeholder="填写作废原因"
        confirm-text="作废"
        @confirm="confirmBatchVoid"
      />
    </template>

    <template v-else>
      <FilterBar @search="searchPending">
        <template #left>
          <el-segmented :model-value="view" :options="VIEW_OPTIONS" @change="switchView($event as 'list' | 'pending')" />
        </template>
        <FilterItem label="供应商" :text="pendingFilter.partnerId ? (pendingPartnerName ?? '已选') : ''" @clear="pendingFilter.partnerId = undefined">
          <SupplierSelect v-model="pendingFilter.partnerId" v-model:label="pendingPartnerName" clearable placeholder="全部供应商、加工厂" />
        </FilterItem>
        <FilterItem label="主体" :text="pendingFilter.companyId ? (pendingCompanyName ?? '已选') : ''" @clear="pendingFilter.companyId = undefined">
          <CompanySelect v-model="pendingFilter.companyId" v-model:label="pendingCompanyName" clearable placeholder="全部主体" />
        </FilterItem>
        <FilterItem label="月份" :text="pendingFilter.month" @clear="pendingFilter.month = ''">
          <el-select v-model="pendingFilter.month" filterable clearable placeholder="全部月份" value-on-clear="">
            <el-option v-for="m in pendingMonths" :key="m.month" :label="`${m.month}（${m.groups} 组）`" :value="m.month" />
          </el-select>
        </FilterItem>
      </FilterBar>

      <el-table
        ref="pendingTableRef"
        v-loading="pendingLoading"
        :data="pending"
        :row-key="(r: PendingStatementRow) => `${r.companyId}-${r.partnerId}-${r.month}`"
        scrollbar-always-on
        @selection-change="selectedPending = $event"
      >
        <el-table-column v-if="canEdit" type="selection" width="40" fixed="left" reserve-selection />
        <el-table-column label="供应商" min-width="160" fixed="left">
          <template #default="{ row }">
            <span class="code dim">{{ (row as PendingStatementRow).partnerCode }}</span> {{ (row as PendingStatementRow).partnerName }}
          </template>
        </el-table-column>
        <el-table-column label="主体" prop="companyName" width="140" />
        <el-table-column label="月份" prop="month" width="96" class-name="num" />
        <el-table-column label="单据" width="80" class-name="num" align="right">
          <template #default="{ row }">{{ (row as PendingStatementRow).docCount }} 张</template>
        </el-table-column>
        <el-table-column label="实付（估）" width="130" class-name="num" align="right">
          <template #default="{ row }">{{ formatMoney((row as PendingStatementRow).amount) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="236" fixed="right" :show-overflow-tooltip="false">
          <template #default="{ row }">
            <template v-if="canEdit">
              <el-button link type="primary" :loading="creatingRow === row" :disabled="creatingRow !== null && creatingRow !== row"
                         @click="createFrom(row as PendingStatementRow)">生成对账单</el-button>
              <el-button link @click="openCreate(row as PendingStatementRow)">改期间再生成</el-button>
            </template>
            <span v-else class="dim">—</span>
          </template>
        </el-table-column>
        <template #empty><TableEmpty :error="pendingError" :text="pendingEmptyText" @retry="loadPendingPage" /></template>
      </el-table>

      <el-pagination v-if="!pendingError" v-model:current-page="pendingPage" v-model:page-size="pendingSize" class="pagination" layout="total, sizes, prev, pager, next"
        :page-sizes="pendingPageSizes" :total="pendingTotal" />

      <BatchBar
        v-if="canEdit"
        :rows="selectedPending"
        :table="pendingTableRef"
        :actions="pendingBatchActions"
        unit="张"
        :row-name="(r: PendingStatementRow) => `${r.partnerName}（${r.month}）`"
        @done="onPendingBatchDone"
      />
    </template>

    <el-dialog v-model="visible" title="生成对账单" width="min(560px, 94vw)" :before-close="guard.beforeClose">
      <el-form ref="formRef" class="form-grid" :model="form" :rules="rules" label-position="top">
        <el-form-item label="主体" prop="companyId">
          <CompanySelect v-model="form.companyId" placeholder="选主体" />
        </el-form-item>
        <el-form-item label="供应商或加工厂" prop="partnerId">
          <SupplierSelect v-model="form.partnerId" v-model:label="form.partnerName" placeholder="选一家" />
        </el-form-item>
        <el-form-item label="期间" prop="period" class="full">
          <DateRange v-model="form.period" :clearable="false" style="width: 100%" />
        </el-form-item>
        <el-form-item label="备注" class="full">
          <el-input v-model="form.remark" maxlength="500" placeholder="选填" />
        </el-form-item>
      </el-form>
      <div class="dim small">把这段时间里这家还没对过的已审核采购入库、采购退货、已登记回货和扣款都拉进来，生成草稿。</div>
      <template #footer>
        <el-button @click="visible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="create">生成</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.small {
  font-size: 11.5px;
}

:global(.statement-toast-link) {
  color: var(--lm-accent-line);
  text-decoration: underline;
}
</style>
