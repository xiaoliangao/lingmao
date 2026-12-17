<script setup lang="ts">
import { computed, onActivated, onMounted, reactive, ref, shallowRef, watch } from 'vue'
import axios from 'axios'
import { ElMessage, ElMessageBox, type TableInstance } from 'element-plus'
import { qcApi } from '@/api/quality'
import BatchBar from '@/components/BatchBar.vue'
import type { BatchAction, BatchResult } from '@/components/batchBar'
import FilterBar from '@/components/FilterBar.vue'
import StatusTag from '@/components/StatusTag.vue'
import { reloadOnConflict } from '@/components/doc/docUtils'
import { useLatestRequest } from '@/composables/useLatestRequest'
import { PAGE_SIZES } from '@/composables/useTable'
import { useUserStore } from '@/stores/user'
import type { QcReworkStatus, QcRow } from '@/types/quality'
import { formatDate, formatDateTime, formatQty } from '@/utils/format'
import { ApiError } from '@/utils/request'
import { orderLink, sourceLink } from './qcLinks'

/**
 * 质检页的"不合格、返修"页签：尾期验货不合格还没返修完的回货，分「待安排」「返修中」两块各自翻页。
 * 「返修」写返修说明（回货拉回工厂）→ 返修中；「返修完成」→ 这批回货回到待检，再验一次（emit done，待检页签刷新）
 */
const emit = defineEmits<{ done: []; reworked: [] }>()
const user = useUserStore()
const canEdit = computed(() => user.hasPerm('quality:inspection:edit'))
const status = ref<QcReworkStatus>('PENDING')
const page = ref(1)
const size = ref(PAGE_SIZES[0]!)
const pageSizes = PAGE_SIZES
const rows = shallowRef<QcRow[]>([])
/** 当前 rows 是按哪个状态取回来的；与 status 不一致时不显示（兜底防止跨状态串行） */
const rowsStatus = ref<QcReworkStatus | null>(null)
const total = ref(0)
const loading = ref(false)
/** 当前状态的列表页请求失败（提示已由 request.ts 弹出，表格空态显示文案与重试） */
const failed = ref(false)
const counts = reactive<Record<QcReworkStatus, number | null>>({ PENDING: null, REWORKING: null })
const tableRef = ref<TableInstance>()
const selected = ref<QcRow[]>([])
const STATUS_LABEL: Record<QcReworkStatus, string> = { PENDING: '待安排', REWORKING: '返修中' }
const isReworking = computed(() => status.value === 'REWORKING')
const statusLabel = computed(() => STATUS_LABEL[status.value])
const visibleRows = computed<QcRow[]>(() => (rowsStatus.value === status.value ? rows.value : []))
const visibleTotal = computed(() => (rowsStatus.value === status.value ? total.value : 0))
const canRework = (row: QcRow) => status.value === 'PENDING' && !row.reworkTime
const canMarkDone = (row: QcRow) => status.value === 'REWORKING' && !!row.reworkTime

const segmentOptions = computed(() => [
  { label: counts.PENDING == null ? '待安排' : `待安排 ${counts.PENDING}`, value: 'PENDING' as QcReworkStatus },
  { label: counts.REWORKING == null ? '返修中' : `返修中 ${counts.REWORKING}`, value: 'REWORKING' as QcReworkStatus },
])

const emptyText = computed(() => (isReworking.value
  ? '没有返修中的回货：安排返修后的回货会列在这里，返修回来后点「返修完成」'
  : '没有待安排返修的回货：尾期验货不合格的回货会列在这里'))

const batchActions: BatchAction<QcRow>[] = [
  {
    label: '标完成',
    perm: 'quality:inspection:edit',
    can: canMarkDone,
    confirm: '标记为返修完成后，对应回货单将回到待检列表等待重新验货。',
    run: (r, o) => qcApi.reworkDone(r.id, { version: r.version }, r.companyId, o),
  },
]

function onBatchDone(result: BatchResult<QcRow>) {
  void load()
  if (result.succeeded.length > 0) emit('done')
}

const listRequest = useLatestRequest()
let listSeq = 0

function clearListState() {
  tableRef.value?.clearSelection()
  selected.value = []
  rows.value = []
  rowsStatus.value = null
  total.value = 0
}

async function load() {
  const current = ++listSeq
  const read = listRequest.begin()
  const active = status.value
  const other: QcReworkStatus = active === 'PENDING' ? 'REWORKING' : 'PENDING'
  loading.value = true
  failed.value = false
  try {
    const [pageSettled, otherSettled] = await read.run(() => Promise.allSettled([
      qcApi.reworks({ status: active, page: page.value, size: size.value }),
      qcApi.reworks({ status: other, page: 1, size: 1 }),
    ]))
    if (current !== listSeq || !read.current()) return
    let unexpectedError: unknown = null
    if (pageSettled.status === 'fulfilled') {
      rows.value = pageSettled.value.list
      rowsStatus.value = active
      total.value = pageSettled.value.total
      counts[active] = pageSettled.value.total
    } else if (!axios.isCancel(pageSettled.reason)) {
      clearListState()
      counts[active] = null
      failed.value = true
      if (!(pageSettled.reason instanceof ApiError)) {
        unexpectedError = pageSettled.reason
      }
    }
    if (otherSettled.status === 'fulfilled') {
      counts[other] = otherSettled.value.total
    } else if (!axios.isCancel(otherSettled.reason)) {
      counts[other] = null
      if (!unexpectedError && !(otherSettled.reason instanceof ApiError)) {
        unexpectedError = otherSettled.reason
      }
    }
    if (unexpectedError) throw unexpectedError
  } finally {
    if (current === listSeq) loading.value = false
  }
}

function onStatusChange() {
  clearListState()
  failed.value = false
  if (page.value !== 1) {
    ++listSeq
    listRequest.cancel()
    loading.value = true
    page.value = 1
  } else {
    void load()
  }
}

watch([page, size], () => void load())
onMounted(load)
let activated = false
onActivated(() => {
  if (!activated) {
    activated = true
    return
  }
  void load()
})

async function rework(row: QcRow) {
  let note: string
  try {
    ({ value: note } = await ElMessageBox.prompt(
      '回货拉回工厂返修，这批变「返修中」。工厂返修回来点「返修完成」，回到待检再验一次；这次的验货记录留着。',
      `返修 ${row.sourceNo}`,
      { inputPlaceholder: '返修说明：返修什么、多少件、工厂哪天送回', confirmButtonText: '返修', cancelButtonText: '取消',
        inputValidator: (v) => (v && v.trim() ? true : '要写返修说明') },
    ))
  } catch {
    return
  }
  try {
    await qcApi.rework(row.id, { version: row.version, note: note.trim() }, row.companyId)
    ElMessage.success(`${row.sourceNo} 返修中，返修回来点「返修完成」`)
    void load()
    emit('reworked')
  } catch (e) {
    if (reloadOnConflict(e, load)) return
    throw e
  }
}

async function reworkDone(row: QcRow) {
  try {
    await ElMessageBox.confirm(`${row.sourceNo} 返修回来了，回到待检，再验第 ${row.attemptNo + 1} 次。`, '返修完成',
      { confirmButtonText: '返修完成', cancelButtonText: '取消' })
  } catch {
    return
  }
  try {
    await qcApi.reworkDone(row.id, { version: row.version }, row.companyId)
    tableRef.value?.toggleRowSelection(row, false)
    ElMessage.success(`${row.sourceNo} 回到待检，验第 ${row.attemptNo + 1} 次`)
    void load()
    emit('done')
  } catch (e) {
    if (reloadOnConflict(e, load)) return
    throw e
  }
}

defineExpose({ reload: load })
</script>

<template>
  <div>
    <FilterBar>
      <template #left>
        <el-segmented v-model="status" :options="segmentOptions" @change="onStatusChange" />
      </template>
    </FilterBar>

    <el-table
      ref="tableRef"
      v-loading="loading"
      :data="visibleRows"
      row-key="id"
      scrollbar-always-on
      @selection-change="selected = $event"
    >
      <el-table-column v-if="canEdit && isReworking" type="selection" width="40" fixed="left" reserve-selection :selectable="canMarkDone" />
      <el-table-column label="回货单" width="170" fixed="left">
      <template #default="{ row }">
        <router-link v-if="sourceLink(row as QcRow)" class="code link" :to="sourceLink(row as QcRow)!">{{ row.sourceNo }}</router-link>
        <span v-else class="code">{{ row.sourceNo }}</span>
      </template>
    </el-table-column>
    <el-table-column label="生产单 · 加工厂" width="190">
      <template #default="{ row }">
        <router-link v-if="orderLink(row as QcRow)" class="code link" :to="orderLink(row as QcRow)!">{{ row.prdOrderNo }}</router-link>
        <span class="dim"> · {{ row.partnerName }}</span>
      </template>
    </el-table-column>
    <el-table-column label="货品" min-width="160" prop="targetDesc" />
    <el-table-column label="最近一次验货" width="240" :show-overflow-tooltip="false">
      <template #default="{ row }">
        第 {{ row.attemptNo }} 次 · {{ formatDate(row.inspectDate) }} · 抽 {{ formatQty(row.sampleQty) }}，不合格 {{ formatQty(row.defectQty) }}
        <div class="dim small">{{ row.note }}</div>
      </template>
    </el-table-column>
    <el-table-column label="返修说明" width="220" :show-overflow-tooltip="false">
      <template #default="{ row }">
        <template v-if="row.reworkNote">
          {{ row.reworkNote }}
          <div class="dim small">{{ row.reworkByName ?? '—' }} {{ formatDateTime(row.reworkTime) }}</div>
        </template>
        <span v-else class="dim">还没安排</span>
      </template>
    </el-table-column>
    <el-table-column label="状态" width="96">
      <template #default="{ row }">
        <StatusTag :tone="row.reworkTime ? 'progress' : 'danger'">{{ row.reworkTime ? '返修中' : '不合格' }}</StatusTag>
      </template>
    </el-table-column>
    <el-table-column label="操作" width="110" fixed="right">
      <template #default="{ row }">
        <template v-if="canEdit">
          <el-button v-if="canRework(row as QcRow)" link type="primary" @click="rework(row as QcRow)">返修</el-button>
          <el-button v-else-if="canMarkDone(row as QcRow)" link type="primary" @click="reworkDone(row as QcRow)">返修完成</el-button>
        </template>
        <span v-else class="dim">—</span>
      </template>
      </el-table-column>
      <template #empty>
        <span v-if="failed" class="empty-state">没取到「{{ statusLabel }}」的回货<el-button link type="primary" class="retry-btn" @click="load">重试</el-button></span>
        <span v-else-if="!loading">{{ emptyText }}</span>
      </template>
    </el-table>

    <el-pagination
      v-if="!failed"
      v-model:current-page="page"
      v-model:page-size="size"
      class="pagination"
      layout="total, sizes, prev, pager, next"
      :page-sizes="pageSizes"
      :total="visibleTotal"
    />

    <BatchBar
      v-if="canEdit && isReworking"
      :rows="selected"
      :table="tableRef"
      :actions="batchActions"
      unit="批"
      :row-name="(r: QcRow) => r.sourceNo"
      @done="onBatchDone"
    />
  </div>
</template>

<style scoped>
.link {
  color: var(--lm-accent);
  text-decoration: none;
}

.small {
  font-size: 12px;
}

.empty-state .el-button.retry-btn {
  height: auto;
  margin-left: 4px;
  padding: 0 4px;
  color: var(--lm-accent);
}
</style>
