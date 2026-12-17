<script setup lang="ts">
import { computed, onActivated, reactive, ref } from 'vue'
import { ElMessage, type TableInstance } from 'element-plus'
import { qcApi } from '@/api/quality'
import BatchBar from '@/components/BatchBar.vue'
import type { BatchAction, BatchResult } from '@/components/batchBar'
import DateRange from '@/components/DateRange.vue'
import FilterBar from '@/components/FilterBar.vue'
import FilterItem from '@/components/FilterItem.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import TableEmpty from '@/components/TableEmpty.vue'
import { todayStr } from '@/components/doc/docUtils'
import { useDict } from '@/composables/useDict'
import { useTable } from '@/composables/useTable'
import { useUserStore } from '@/stores/user'
import { QC_KIND, type QcKind, type QcPendingRow } from '@/types/quality'
import { isFutureBusinessDay } from '@/utils/businessDate'
import { formatDate, formatDateRange, formatQty } from '@/utils/format'
import { buildBatchPassQcForm, canBatchPassQcRow } from './qcBatch'
import { orderLink, sourceLink } from './qcLinks'

/**
 * 质检页的"待检"页签：最近 30 天已审核还没验的采购入库、回货，加上返修完成等再验的回货（排在最前）。
 *
 *   <QcPendingList ref="pendingRef" @inspect="(kind, sourceId) => …" @batch-done="reloadAll" />
 */
const emit = defineEmits<{
  inspect: [kind: QcKind, sourceId: string]
  batchDone: []
}>()
const user = useUserStore()
const canEdit = computed(() => user.hasPerm('quality:inspection:edit'))
const unitLabel = useDict('unit').labelOf

const tableRef = ref<TableInstance>()
const batchRef = ref<{ run: (action: BatchAction<QcPendingRow>) => Promise<void> }>()
const selected = ref<QcPendingRow[]>([])
const batchVisible = ref(false)
const batchForm = reactive({ inspectDate: todayStr() })

const canBatchPass = canBatchPassQcRow
const passableCount = computed(() => selected.value.filter(canBatchPass).length)
const skippedCount = computed(() => selected.value.length - passableCount.value)

function openBatchPass() {
  if (!passableCount.value) {
    ElMessage.warning('勾的都是复检，点「验货」一条条看')
    return
  }
  batchForm.inspectDate = todayStr()
  batchVisible.value = true
}

function confirmBatchPass() {
  if (!batchForm.inspectDate) {
    ElMessage.warning('请选检验日期')
    return
  }
  const inspectDate = batchForm.inspectDate
  batchVisible.value = false
  void batchRef.value?.run({
    label: '批量合格',
    perm: 'quality:inspection:edit',
    can: canBatchPass,
    skipConfirm: true,
    run: async (row, options) => {
      const source = await qcApi.source(row.kind, row.sourceId, options)
      if (source.attemptNo > 1) {
        throw new Error('复检的要点「验货」一条条看')
      }
      const form = buildBatchPassQcForm(source, inspectDate)
      if (!form) {
        throw new Error('几种单位混着，没有建议抽检数，点「验货」填')
      }
      await qcApi.create(form, source.companyId, options)
    },
  })
}

function onBatchDone(result: BatchResult<QcPendingRow>) {
  if (result.succeeded.length > 0) emit('batchDone')
  else void load()
}

const KIND_OPTIONS = [
  { label: '全部', value: '' },
  { label: '回货', value: 'FINAL' },
  { label: '来料', value: 'INCOMING' },
]
const partnerName = ref<string | null>(null)
const dates = ref<[string, string] | null>(null)

const { query, page, size, pageSizes, list, total, loading, error, load, search } = useTable({
  normalize: ({ kind, partnerId, ...rest }) => ({
    ...rest,
    kind: kind || undefined,
    partnerId: partnerId || undefined,
  }),
  fetch: qcApi.pending,
  query: {
    keyword: '',
    kind: '' as '' | 'FINAL' | 'INCOMING',
    partnerId: undefined as string | null | undefined,
    dateFrom: undefined as string | undefined,
    dateTo: undefined as string | undefined,
  },
})

function onDates(val: [string, string] | null | undefined) {
  dates.value = val ?? null
  query.dateFrom = val?.[0]
  query.dateTo = val?.[1]
}

let activated = false
onActivated(() => {
  if (!activated) {
    activated = true
    return
  }
  void load()
})

const emptyText = computed(() => (query.keyword.trim() || query.kind || query.partnerId || query.dateFrom
  ? '没有符合条件的待检单据：清空筛选看全部'
  : '没有待检的：最近 30 天审核过的采购入库、登记的回货都验过了'))

defineExpose({ reload: load })
</script>

<template>
  <div>
    <FilterBar v-model:keyword="query.keyword" placeholder="来源单号、生产单号、供应商、货品" @search="search">
      <template #left>
        <el-segmented v-model="query.kind" :options="KIND_OPTIONS" @change="search" />
      </template>
      <FilterItem label="供应商 / 加工厂" :text="query.partnerId ? (partnerName ?? '已选') : ''" @clear="query.partnerId = undefined">
        <SupplierSelect v-model="query.partnerId" v-model:label="partnerName" clearable placeholder="全部供应商、加工厂" />
      </FilterItem>
      <FilterItem label="到货日期" :text="formatDateRange(dates)" @clear="onDates(null)">
        <DateRange :model-value="dates" @update:model-value="onDates" />
      </FilterItem>
    </FilterBar>

    <el-table
      ref="tableRef"
      v-loading="loading"
      :data="list"
      :row-key="(r: QcPendingRow) => `${r.kind}-${r.sourceId}`"
      scrollbar-always-on
      @selection-change="selected = $event"
    >
      <el-table-column v-if="canEdit" type="selection" width="40" fixed="left" reserve-selection :selectable="canBatchPass" />
      <el-table-column label="来源单" width="170" fixed="left">
        <template #default="{ row }">
          <router-link v-if="sourceLink(row as QcPendingRow)" class="code link" :to="sourceLink(row as QcPendingRow)!">{{ row.sourceNo }}</router-link>
          <span v-else class="code">{{ row.sourceNo }}</span>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="148">
        <template #default="{ row }">
          {{ QC_KIND[(row as QcPendingRow).kind] }}
          <span v-if="(row as QcPendingRow).attemptNo > 1" class="flag">第 {{ row.attemptNo }} 次</span>
        </template>
      </el-table-column>
      <el-table-column label="供应商" width="130" prop="partnerName" />
      <el-table-column label="货品" min-width="200" prop="targetDesc" />
      <el-table-column label="生产单" width="160">
        <template #default="{ row }">
          <router-link v-if="orderLink(row as QcPendingRow)" class="code link" :to="orderLink(row as QcPendingRow)!">{{ row.prdOrderNo }}</router-link>
          <span v-else class="dim">—</span>
        </template>
      </el-table-column>
      <el-table-column label="批量" width="130" class-name="num" align="right">
        <template #default="{ row }">
          <template v-if="row.lotQty != null">{{ formatQty(row.lotQty) }} {{ unitLabel(row.unit) }}</template>
          <span v-else class="dim">几种单位</span>
        </template>
      </el-table-column>
      <el-table-column label="到货" width="104" class-name="num">
        <template #default="{ row }">{{ formatDate(row.sourceDate) }}</template>
      </el-table-column>
      <el-table-column label="主体" width="120" prop="companyName" />
      <el-table-column label="操作" width="90" fixed="right">
        <template #default="{ row }">
          <el-button v-if="canEdit" link type="primary" @click="emit('inspect', row.kind, row.sourceId)">验货</el-button>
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
      unit="条"
      :row-name="(r: QcPendingRow) => r.sourceNo"
      @done="onBatchDone"
    >
      <template #default="{ running }">
        <el-button type="primary" size="small" :disabled="running" @click="openBatchPass">批量合格</el-button>
      </template>
    </BatchBar>

    <el-dialog v-model="batchVisible" :title="`批量合格（${passableCount} 条）`" width="min(420px, 94vw)" append-to-body>
      <p class="dim batch-desc">
        逐条按 AQL 2.5 建议抽检数、不合格数 0、结论「合格」登记检验记录。{{ skippedCount ? `另外 ${skippedCount} 条是复检，不在里面。` : '' }}
      </p>
      <el-form label-position="top">
        <el-form-item label="检验日期" required>
          <el-date-picker
            v-model="batchForm.inspectDate"
            type="date"
            value-format="YYYY-MM-DD"
            :disabled-date="isFutureBusinessDay"
            :clearable="false"
            style="width: 100%"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="batchVisible = false">取消</el-button>
        <el-button type="primary" @click="confirmBatchPass">确定合格</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.link {
  color: var(--lm-accent);
  text-decoration: none;
}

.flag {
  margin-left: 4px;
  padding: 0 6px;
  border-radius: var(--lm-radius-sm);
  background: var(--lm-pending-bg);
  color: var(--lm-pending-text);
  font-size: 12px;
}

.batch-desc {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.6;
}
</style>
