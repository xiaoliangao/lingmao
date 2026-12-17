<script setup lang="ts">
import { computed, onActivated, ref } from 'vue'
import { useRouter } from 'vue-router'
import dayjs from 'dayjs'
import { ElMessage, type TableInstance } from 'element-plus'
import { supplierApi } from '@/api/supplier'
import { SUPPLIER_STATUS, type SupplierRow, type SupplierStatus } from '@/types/supplier'
import { useTable } from '@/composables/useTable'
import { useDict } from '@/composables/useDict'
import { useUserStore } from '@/stores/user'
import PageHeader from '@/components/PageHeader.vue'
import FilterBar from '@/components/FilterBar.vue'
import FilterItem from '@/components/FilterItem.vue'
import LineSelect from '@/components/LineSelect.vue'
import StatusTag from '@/components/StatusTag.vue'
import UserSelect from '@/components/UserSelect.vue'
import BatchBar from '@/components/BatchBar.vue'
import BatchReasonDialog from '@/components/BatchReasonDialog.vue'
import ImportDialog from '@/components/ImportDialog.vue'
import TableEmpty from '@/components/TableEmpty.vue'
import type { BatchAction } from '@/components/batchBar'
import { nextNewPath } from '@/utils/newTab'
import { useFieldAccess } from '@/composables/useFieldAccess'
import { useProductLines } from '@/composables/useProductLines'
import { canAuditSupplier, canDeleteSupplier, canSubmitSupplier } from './supplierBatch'
const { canSeeSupplierContact } = useFieldAccess()

const router = useRouter()
const store = useUserStore()
const categoryDict = useDict('supplier_category')
const settleDict = useDict('settle_method')
const payDict = useDict('pay_method')

// ---------- 列表 ----------
const { query, page, size, pageSizes, list, total, loading, error, load, search, exporting, exportFile, exportSelected: exportSelectedRows } = useTable({
  fetch: supplierApi.page,
  query: {
    keyword: '',
    category: '',
    status: [] as SupplierStatus[],
    level: undefined as string | undefined,
    productLine: undefined as string | undefined,
    buyerId: undefined as string | null | undefined,
    toApprove: undefined as boolean | undefined,
    missingCredit: undefined as boolean | undefined,
    certExpiring: undefined as boolean | undefined,
  },
  exportUrl: '/api/suppliers/export',
  exportName: '供应商.xlsx',
})

let activated = false
onActivated(() => {
  if (!activated) {
    activated = true
    return
  }
  void load()
})

/** 分类分段：全部 + 字典里启用的分类 */
const categoryOptions = computed(() => [
  { label: '全部', value: '' },
  ...categoryDict.enabled.value.map((option) => ({ label: option.label, value: option.value })),
])

const STATUS_OPTIONS = Object.entries(SUPPLIER_STATUS).map(([value, { label }]) => ({ value: value as SupplierStatus, label }))
/** 等级：领猫的 N、A、B、C 级（用户 12-09 定） */
const LEVELS = ['A', 'B', 'C', 'N']

/** "只看"里的三个开关：勾了是 true，没勾不发（undefined），后端不按它筛 */
const FLAGS = [
  { key: 'toApprove', label: '待我审批' },
  { key: 'certExpiring', label: '证照 30 天内到期' },
  { key: 'missingCredit', label: '缺信用代码' },
] as const
type FlagKey = (typeof FLAGS)[number]['key']
const flags = computed<FlagKey[]>({
  get: () => FLAGS.filter((flag) => query[flag.key]).map((flag) => flag.key),
  set: (keys) => {
    for (const flag of FLAGS) query[flag.key] = keys.includes(flag.key) ? true : undefined
  },
})

const statusText = computed(() => query.status.map((status) => SUPPLIER_STATUS[status].label).join('、'))
const flagText = computed(() => FLAGS.filter((flag) => query[flag.key]).map((flag) => flag.label).join('、'))
/**
 * 选了负责采购员以后小标签上的字。UserSelect 只给 id，名字从按他筛出来的行里取（这些行的采购员都是他）；
 * 一行都没有时只能写"已选"
 */
const buyerName = computed(() => (query.buyerId ? list.value.find((row) => row.buyerId === query.buyerId)?.buyerName : null) ?? null)
const buyerText = computed(() => (query.buyerId ? (buyerName.value ?? '已选') : ''))

const filtered = computed(
  () => !!(query.keyword.trim() || query.category || query.status.length || query.level || query.productLine || query.buyerId || flagText.value),
)

/** 品类线一列：只有一条线的人不显示（RFC 013 §2） */
const lines = useProductLines()
const multiLine = lines.multi
function lineNames(row: SupplierRow) {
  return row.productLines.map((value) => lines.labelOf(value)).join('、')
}

function categoryNames(row: SupplierRow) {
  return row.categories.map((value) => categoryDict.labelOf(value)).join('、')
}

function settleText(row: SupplierRow) {
  const method = settleDict.labelOf(row.settleMethod)
  return row.creditDays ? `${method} ${row.creditDays} 天`.trim() : method
}

/** 证照一列：几份；30 天内到期、过期的标出来 */
function certInfo(row: SupplierRow): { text: string; tone: '' | 'warn' | 'danger' } {
  if (row.certCount === 0) return { text: '没传', tone: '' }
  if (!row.certEarliestUntil) return { text: `${row.certCount} 份`, tone: '' }
  const days = dayjs(row.certEarliestUntil).diff(dayjs().startOf('day'), 'day')
  if (days < 0) return { text: `${row.certCount} 份，有过期的`, tone: 'danger' }
  if (days <= 30) return { text: `${row.certCount} 份，${days} 天后到期`, tone: 'warn' }
  return { text: `${row.certCount} 份`, tone: '' }
}

function openDetail(row: SupplierRow) {
  void router.push(`/suppliers/${row.id}`)
}

function onRowClick(row: SupplierRow, column: { type?: string } | null) {
  if (column?.type !== 'selection') openDetail(row)
}

// ---------- 新建 ----------

// ---------- 导入：合作中（领猫里在用的，要准入权限）或待准入 ----------
const canAdmit = computed(() => store.hasPerm('supplier:supplier:admit'))
const importVisible = ref(false)
const importStatus = ref<'ACTIVE' | 'PENDING_ADMIT'>('PENDING_ADMIT')

function openImport(status: 'ACTIVE' | 'PENDING_ADMIT') {
  importStatus.value = status
  importVisible.value = true
}

// ---------- 勾选、批量 ----------
const tableRef = ref<TableInstance>()
const batchRef = ref<{ run: (action: BatchAction<SupplierRow>) => Promise<void> }>()
const selected = ref<SupplierRow[]>([])
const rejectVisible = ref(false)
const rejectableCount = computed(() => selected.value.filter(canAuditSupplier).length)
const rejectSkippedCount = computed(() => selected.value.length - rejectableCount.value)
const rejectDesc = computed(() =>
  `驳回后回到「待准入」，申请人照着原因改好再提交。${rejectSkippedCount.value ? `另外 ${rejectSkippedCount.value} 家不是审批中，跳过。` : ''}`,
)

function openReject() {
  if (!rejectableCount.value) {
    ElMessage.warning('选中的供应商现在都不能驳回（只有审批中的能驳回）')
    return
  }
  rejectVisible.value = true
}

function confirmReject(reason: string) {
  void batchRef.value?.run({
    label: '驳回',
    perm: 'supplier:supplier:admit',
    can: canAuditSupplier,
    skipConfirm: true,
    run: (row, options) => supplierApi.reject(row.id, reason, options),
  })
}

const batchActions: BatchAction<SupplierRow>[] = [
  {
    label: '提交',
    perm: 'supplier:supplier:edit',
    can: canSubmitSupplier,
    confirm: '提交准入审批；缺资料的会列出原因并留着勾。',
    run: (row, options) => supplierApi.submit(row.id, options),
  },
  {
    label: '通过',
    perm: 'supplier:supplier:admit',
    can: canAuditSupplier,
    confirm: '通过后能选进采购单、生产单；自己申请的不能自己批。',
    run: (row, options) => supplierApi.audit(row.id, options),
  },
  {
    label: '停用',
    perm: 'supplier:supplier:edit',
    can: (row) => row.status === 'ACTIVE',
    run: (row, options) => supplierApi.disable(row.id, options),
    confirm: '停用后新的采购单、生产单选不到它们；已有单据照常入库、回货。随时可以恢复合作。',
  },
  {
    label: '恢复合作',
    perm: 'supplier:supplier:edit',
    can: (row) => row.status === 'DISABLED',
    run: (row, options) => supplierApi.enable(row.id, options),
  },
  {
    label: '删除',
    perm: 'supplier:supplier:remove',
    danger: true,
    can: canDeleteSupplier,
    confirm: '删除后无法恢复。被物料、价格、单据用过的删不掉，请改成停用。',
    run: (row, options) => supplierApi.remove(row.id, options),
  },
]

const exportingSelected = ref(false)
async function exportSelected() {
  exportingSelected.value = true
  try {
    await exportSelectedRows(selected.value.map((row) => row.id))
  } finally {
    exportingSelected.value = false
  }
}
</script>

<template>
  <div>
    <PageHeader>
      <template #actions>
        <template v-if="store.hasPerm('supplier:supplier:import')">
          <el-dropdown v-if="canAdmit" trigger="click" @command="openImport">
            <el-button icon="Upload">导入</el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="ACTIVE">按「合作中」导入（领猫里在用的）</el-dropdown-item>
                <el-dropdown-item command="PENDING_ADMIT">按「待准入」导入（还要走准入审批）</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <el-button v-else icon="Upload" @click="openImport('PENDING_ADMIT')">导入</el-button>
        </template>
        <el-button v-perm="'supplier:supplier:export'" icon="Download" :loading="exporting" @click="exportFile">导出</el-button>
        <el-button v-perm="'supplier:supplier:add'" type="primary" icon="Plus" @click="router.push(nextNewPath('/suppliers/new'))">新建供应商</el-button>
      </template>
    </PageHeader>

    <FilterBar v-model:keyword="query.keyword" :placeholder="canSeeSupplierContact ? '编码、名称、联系人' : '编码、名称'" @search="search">
      <template #left>
        <el-segmented v-model="query.category" :options="categoryOptions" @change="search" />
      </template>
      <FilterItem label="状态" :text="statusText" @clear="query.status = []">
        <el-checkbox-group v-model="query.status">
          <el-checkbox v-for="option in STATUS_OPTIONS" :key="option.value" :value="option.value">{{ option.label }}</el-checkbox>
        </el-checkbox-group>
      </FilterItem>
      <FilterItem label="只看" :text="flagText" @clear="flags = []">
        <el-checkbox-group v-model="flags">
          <el-checkbox v-for="flag in FLAGS" :key="flag.key" :value="flag.key">{{ flag.label }}</el-checkbox>
        </el-checkbox-group>
      </FilterItem>
      <FilterItem label="等级" :text="query.level ? `${query.level} 级` : ''" @clear="query.level = undefined">
        <el-select v-model="query.level" clearable filterable placeholder="全部">
          <el-option v-for="level in LEVELS" :key="level" :label="`${level} 级`" :value="level" />
        </el-select>
      </FilterItem>
      <FilterItem v-if="multiLine" label="品类线" :text="query.productLine ? lines.labelOf(query.productLine) : ''" @clear="query.productLine = undefined">
        <LineSelect v-model="query.productLine" clearable placeholder="全部品类线" />
      </FilterItem>
      <FilterItem label="负责采购员" :text="buyerText" @clear="query.buyerId = undefined">
        <UserSelect v-model="query.buyerId" :label="buyerName" clearable />
      </FilterItem>
    </FilterBar>

    <el-table
      ref="tableRef"
      v-loading="loading"
      row-key="id"
      :data="list"
      class="clickable"
      @selection-change="selected = $event"
      @row-click="onRowClick"
    >
      <el-table-column type="selection" width="40" reserve-selection />
      <el-table-column prop="code" label="编码" width="110" class-name="code" />
      <el-table-column label="简称" min-width="220">
        <template #default="{ row }">
          <span>{{ (row as SupplierRow).shortName }}</span>
          <span class="dim full-name">{{ (row as SupplierRow).name }}</span>
        </template>
      </el-table-column>
      <el-table-column label="分类" width="130">
        <template #default="{ row }">{{ categoryNames(row as SupplierRow) }}</template>
      </el-table-column>
      <el-table-column v-if="multiLine" label="品类线" width="110">
        <template #default="{ row }">{{ lineNames(row as SupplierRow) }}</template>
      </el-table-column>
      <el-table-column prop="level" label="等级" width="64" />
      <!-- 有"改动待批"的行才放宽到两个标签，平时一个标签的宽（12-06 用户要紧凑） -->
      <el-table-column label="状态" :width="list.some((r) => r.changePending) ? 196 : 104">
        <template #default="{ row }">
          <span class="status">
            <StatusTag :tone="SUPPLIER_STATUS[(row as SupplierRow).status].tone">{{ SUPPLIER_STATUS[(row as SupplierRow).status].label }}</StatusTag>
            <StatusTag v-if="(row as SupplierRow).changePending" tone="pending" title="关键信息改动等审批">改动待批</StatusTag>
          </span>
        </template>
      </el-table-column>
      <el-table-column v-if="canSeeSupplierContact" prop="contact" label="联系人" width="90" />
      <el-table-column label="结算" width="110">
        <template #default="{ row }">{{ settleText(row as SupplierRow) }}</template>
      </el-table-column>
      <el-table-column label="付款方式" width="88">
        <template #default="{ row }">{{ payDict.labelOf((row as SupplierRow).payMethod) }}</template>
      </el-table-column>
      <el-table-column prop="buyerName" label="负责采购员" width="100" />
      <el-table-column label="证照" width="150">
        <template #default="{ row }">
          <span :class="['cert', certInfo(row as SupplierRow).tone]">{{ certInfo(row as SupplierRow).text }}</span>
        </template>
      </el-table-column>
      <template #empty><TableEmpty :error="error" :text="filtered ? '没有符合条件的供应商' : '还没有供应商：点「新建供应商」，或者从领猫导出来再导入'" @retry="load" /></template>
    </el-table>

    <el-pagination
      v-if="!error"
      v-model:current-page="page"
      v-model:page-size="size"
      class="pagination"
      layout="total, sizes, prev, pager, next"
      :page-sizes="pageSizes"
      :total="total"
    />

    <BatchBar ref="batchRef" :rows="selected" :table="tableRef" :actions="batchActions" unit="家" :row-name="(row) => `${row.code} ${row.shortName}`" @done="load">
      <template #default="{ running }">
        <el-button v-perm="'supplier:supplier:admit'" size="small" :disabled="running" @click="openReject">驳回</el-button>
        <el-button v-perm="'supplier:supplier:export'" size="small" :loading="exportingSelected" :disabled="running" @click="exportSelected">导出选中</el-button>
      </template>
    </BatchBar>

    <BatchReasonDialog
      v-model="rejectVisible"
      :draft-identity="selected.filter(canAuditSupplier).map((r) => r.id).sort().join(',')"
      :title="`驳回 ${rejectableCount} 家供应商`"
      :description="rejectDesc"
      label="驳回原因"
      placeholder="写清楚要补什么、改什么"
      confirm-text="驳回"
      @confirm="confirmReject"
    />

    <ImportDialog
      v-model="importVisible"
      :title="importStatus === 'ACTIVE' ? '导入供应商（合作中）' : '导入供应商（待准入）'"
      template-url="/api/suppliers/import-template"
      :import-url="`/api/suppliers/import?status=${importStatus}`"
      @success="search"
    />
  </div>
</template>

<style scoped>
.clickable :deep(.el-table__row) {
  cursor: pointer;
}

.full-name {
  margin-left: 8px;
  font-size: 12px;
}

.status {
  display: inline-flex;
  gap: 4px;
}

.cert.warn {
  color: var(--lm-pending-text);
}

.cert.danger {
  color: var(--lm-danger-text);
}
</style>
