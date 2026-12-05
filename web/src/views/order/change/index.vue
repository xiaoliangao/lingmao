<script setup lang="ts">
import { useUserStore } from '@/stores/user'
import { useLatestRequest } from '@/composables/useLatestRequest'
import { computed, onActivated, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { orderChangeApi } from '@/api/order'
import BatchBar from '@/components/BatchBar.vue'
import BatchReasonDialog from '@/components/BatchReasonDialog.vue'
import type { BatchAction } from '@/components/batchBar'
import DateRange from '@/components/DateRange.vue'
import FilterBar from '@/components/FilterBar.vue'
import FilterItem from '@/components/FilterItem.vue'
import LineSelect from '@/components/LineSelect.vue'
import { useProductLines } from '@/composables/useProductLines'
import PageHeader from '@/components/PageHeader.vue'
import { runDocAction } from '@/components/doc/docUtils'
import { useColumns } from '@/composables/useColumns'
import { useTable } from '@/composables/useTable'
import { CHANGE_TYPE, type ChangeStatus, type ChangeType, type OrderChangeQuery, type OrderChangeRow } from '@/types/order'
import { formatDateRange } from '@/utils/format'
import ChangeTable, { CHANGE_COLUMNS } from './ChangeTable.vue'
/** 本人范围的人不出"我的 / 全部"（走查 T-8a56c5） */
const userScope = useUserStore()

/**
 * 订单变更单列表（/order-changes，docs/api/02 §1.4、§3.14）。没有"新建"：变更从订单详情的"提变更"进来。
 * "已驳回"不是状态（库里是草稿）：发 status=DRAFT&rejected=true；"草稿"发 rejected=false（后端筛，分页才对）。
 * 认 ?status=、?auditForMe=1（首页"待我审核"点进来），只认 /order-changes 自己的地址。
 * 待我审核 = 不列自己建的（自己建的单不能自己审，Q10），勾上时"我的 / 全部"不管用
 */
type TabKey = '' | 'PENDING' | 'REJECTED' | 'DRAFT' | 'APPROVED' | 'VOIDED'
const TAB_KEYS: TabKey[] = ['', 'PENDING', 'REJECTED', 'DRAFT', 'APPROVED', 'VOIDED']

const route = useRoute()
// 变更单号、行尾的审核按钮总在；审核人、费用说明、驳回原因默认不显示，在"显示列"里勾
const cols = useColumns('order-changes', CHANGE_COLUMNS)
const counts = ref<Partial<Record<ChangeStatus | 'REJECTED', number>>>({})
const dateRange = ref<[string, string] | null>(null)

const pickTab = (value: unknown): TabKey => (TAB_KEYS.includes(value as TabKey) ? (value as TabKey) : '')

let countSeq = 0
const loadCountsRequest = useLatestRequest()
async function loadCounts(params: Omit<OrderChangeQuery, 'status' | 'rejected'>) {
  const read = loadCountsRequest.begin()
  const current = ++countSeq
  try {
    const result = await read.run(() => orderChangeApi.counts(params))
    if (!read.current()) return
    if (current === countSeq) counts.value = result
  } catch {
    if (!read.current()) return
    if (current === countSeq) counts.value = {}
  }
}

// 几条品类线的人能按线筛（PRD §3.2；走查 T-120e64：这页原来漏了）
const lines = useProductLines()
const multiLine = lines.multi
const { query, page, size, pageSizes, list, total, loading, load, search } = useTable({
  fetch: ({ tabKey, ...rest }) => {
    void loadCounts(rest)
    const draft = tabKey === 'REJECTED' || tabKey === 'DRAFT'
    return orderChangeApi.page({
      ...rest,
      status: tabKey ? [draft ? 'DRAFT' : (tabKey as ChangeStatus)] : undefined,
      rejected: draft ? tabKey === 'REJECTED' : undefined,
    })
  },
  query: {
    keyword: '',
    tabKey: pickTab(route.query.status),
    changeType: undefined as ChangeType | undefined,
    productLine: '',
    createDateFrom: undefined as string | undefined,
    createDateTo: undefined as string | undefined,
    mine: false,
    auditForMe: route.query.auditForMe === '1',
  },
})

watch(
  () => [route.query.status, route.query.auditForMe],
  ([value, auditForMe]) => {
    if (route.path !== '/order-changes') return
    const tab = pickTab(value)
    const forMe = auditForMe === '1'
    if (tab !== query.tabKey || forMe !== query.auditForMe) {
      query.tabKey = tab
      query.auditForMe = forMe
      search()
    }
  },
)

const tabOptions = computed(() => {
  const c = counts.value
  const rejected = c.REJECTED ?? 0
  const label = (text: string, n: number | undefined) => (n ? `${text} ${n}` : text)
  return [
    { label: '全部', value: '' },
    { label: label('待审核', c.PENDING), value: 'PENDING' },
    { label: label('已驳回', rejected), value: 'REJECTED' },
    { label: label('草稿', Math.max(0, (c.DRAFT ?? 0) - rejected)), value: 'DRAFT' },
    { label: label('已审核', c.APPROVED), value: 'APPROVED' },
    { label: label('已作废', c.VOIDED), value: 'VOIDED' },
  ]
})

const CHANGE_TYPE_OPTIONS = Object.entries(CHANGE_TYPE).map(([value, label]) => ({ value: value as ChangeType, label }))

function onDateChange(val: [string, string] | null | undefined) {
  dateRange.value = val ?? null
  query.createDateFrom = val?.[0]
  query.createDateTo = val?.[1]
}

const filtered = computed(() => !!(query.keyword.trim() || query.tabKey || query.changeType || query.productLine || query.createDateFrom))
const emptyText = computed(() => {
  if (query.auditForMe) return '没有等你审核的变更单（自己提的要别人审）'
  if (query.mine && !filtered.value) return '还没有你提的变更单，切到「全部」看所有人的'
  return '没有符合条件的变更单。已审核的订单在详情页「提变更」'
})

let activated = false
onActivated(() => {
  if (!activated) {
    activated = true
    return
  }
  void load()
})

/** 行尾的审核、驳回：列表行上没有 version，先取一次详情 */
async function quickAct(row: OrderChangeRow, action: 'audit' | 'reject') {
  const detail = await orderChangeApi.get(row.id)
  const ok = await runDocAction(action, `变更单 ${row.no}`, detail.version, (a, body, o) => orderChangeApi.act(row.id, a, body, o), {
    reload: load,
  })
  if (ok) await load()
}

// ---------- 勾选与批量 ----------
const tableRef = ref<InstanceType<typeof ChangeTable>>()
const batchRef = ref<{ run: (action: BatchAction<OrderChangeRow>) => Promise<void> }>()
const selected = ref<OrderChangeRow[]>([])

const batchActions: BatchAction<OrderChangeRow>[] = [
  {
    label: '提交',
    perm: 'order:change:submit',
    can: (r) => r.actions.includes('submit'),
    confirm: '提交后进入待审核状态，等待审批人审核。',
    run: async (r, o) => {
      const detail = await orderChangeApi.get(r.id, o)
      await orderChangeApi.act(r.id, 'submit', { version: detail.version }, o)
    },
  },
  {
    label: '审核',
    perm: 'order:change:audit',
    can: (r) => r.actions.includes('audit'),
    confirm: '审核后将立即改写对应需求订单，下游生产单、采购单和算料单将收到变更提醒。',
    run: async (r, o) => {
      const detail = await orderChangeApi.get(r.id, o)
      await orderChangeApi.act(r.id, 'audit', { version: detail.version }, o)
    },
  },
]

const removeAction: BatchAction<OrderChangeRow> = {
  label: '删除',
  perm: 'order:change:remove',
  danger: true,
  can: (r) => r.actions.includes('remove'),
  confirm: '变更单草稿删除后无法恢复，对应需求订单不受影响。',
  run: (r, o) => orderChangeApi.remove(r.id, o),
}

const rejectVisible = ref(false)
const canReject = (r: OrderChangeRow) => r.actions.includes('reject')
const rejectableCount = computed(() => selected.value.filter(canReject).length)
const rejectSkippedCount = computed(() => selected.value.length - rejectableCount.value)
const rejectDesc = computed(
  () =>
    `驳回后变更单退回草稿状态，制单人修改后可重新提交。${rejectSkippedCount.value ? `另外 ${rejectSkippedCount.value} 张当前不能驳回，将跳过。` : ''}`,
)

function openReject() {
  if (!rejectableCount.value) {
    ElMessage.warning(`选中的 ${selected.value.length} 张当前都不能驳回`)
    return
  }
  rejectVisible.value = true
}

function confirmReject(reason: string) {
  void batchRef.value?.run({
    label: '驳回',
    can: canReject,
    skipConfirm: true,
    run: async (r, o) => {
      const detail = await orderChangeApi.get(r.id, o)
      await orderChangeApi.act(r.id, 'reject', { version: detail.version, reason }, o)
    },
  })
}
</script>

<template>
  <div>
    <PageHeader />

    <FilterBar v-model:keyword="query.keyword" placeholder="变更单号、订单号、SKU 码" :columns="cols" @search="search">
      <template #left>
        <el-segmented v-model="query.tabKey" :options="tabOptions" @change="search" />
      </template>
      <FilterItem v-if="multiLine" label="品类线" :text="lines.labelOf(query.productLine)" @clear="query.productLine = ''">
        <LineSelect v-model="query.productLine" clearable placeholder="全部品类线" />
      </FilterItem>
      <FilterItem label="变更类型" :text="query.changeType ? CHANGE_TYPE[query.changeType] : ''" @clear="query.changeType = undefined">
        <el-select v-model="query.changeType" filterable clearable placeholder="全部类型" :value-on-clear="undefined">
          <el-option v-for="o in CHANGE_TYPE_OPTIONS" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
      </FilterItem>
      <FilterItem label="制单日期" :text="formatDateRange(dateRange)" @clear="onDateChange(null)">
        <DateRange :model-value="dateRange" @update:model-value="onDateChange" />
      </FilterItem>
      <template #right>
        <el-checkbox v-perm="'order:change:audit'" v-model="query.auditForMe" @change="search">待我审核</el-checkbox>
        <el-segmented v-if="userScope.canSeeAll" :disabled="query.auditForMe" v-model="query.mine" :options="[{ label: '我的', value: true }, { label: '全部', value: false }]" @change="search" />
      </template>
    </FilterBar>

    <ChangeTable
      ref="tableRef"
      :rows="list"
      :loading="loading"
      :columns="cols"
      :empty-text="emptyText"
      selectable
      @selection-change="selected = $event"
      @act="quickAct"
    />

    <el-pagination
      v-model:current-page="page"
      v-model:page-size="size"
      class="pagination"
      layout="total, sizes, prev, pager, next"
      :page-sizes="pageSizes"
      :total="total"
    />

    <BatchBar ref="batchRef" :rows="selected" :table="tableRef" unit="张" :actions="batchActions" @done="load">
      <template #default="{ running }">
        <el-button v-perm="'order:change:audit'" size="small" :disabled="running" @click="openReject">驳回</el-button>
        <el-button v-perm="'order:change:remove'" size="small" :disabled="running" @click="batchRef?.run(removeAction)">删除</el-button>
      </template>
    </BatchBar>

    <BatchReasonDialog
      v-model="rejectVisible"
      :title="`驳回 ${rejectableCount} 张变更单`"
      :description="rejectDesc"
      label="驳回原因"
      placeholder="填写驳回原因，制单人可在操作记录中查看"
      confirm-text="驳回"
      @confirm="confirmReject"
    />
  </div>
</template>
