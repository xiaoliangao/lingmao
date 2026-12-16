<script setup lang="ts">
import { useLatestRequest } from '@/composables/useLatestRequest'
import { computed, h, nextTick, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type TableInstance } from 'element-plus'
import { purchaseApi, reorderApi } from '@/api/purchase'
import BatchBar from '@/components/BatchBar.vue'
import type { BatchAction } from '@/components/batchBar'
import FilterBar from '@/components/FilterBar.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import { useColumns } from '@/composables/useColumns'
import { useDict } from '@/composables/useDict'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { PURCHASE_STATUS, type ReorderPickItem, type ReorderRow } from '@/types/purchase'
import { formatPrice, formatQty } from '@/utils/format'
import { useFieldAccess } from '@/composables/useFieldAccess'
const { canSeeCost } = useFieldAccess()
import { useUserStore } from '@/stores/user'
import { useProductLines } from '@/composables/useProductLines'
import LineSelect from '@/components/LineSelect.vue'
import { filterReorderRows } from '../purchaseHelpers'

/**
 * 补货提醒（/reorder，docs/api/03 §1.4、§3.3.8、§3.6）：低于最小库存的物料，勾选后按供应商拆成备货采购单草稿。
 * 行上能改供应商（换了重取单价）、补货量；支持搜索、只看缺供应商、勾选批量设供应商。切走再切回来不重新取：手改的量和供应商留着；要最新的点「重新取」。
 */
interface EditableReorderRow extends ReorderRow {
  supplierIdInput: string | null
  supplierNameInput: string | null
  qtyInput: number
}

const router = useRouter()
const companyId = useUserStore().defaultCompanyId
/** 勾选、选品类线只是为了生成备货采购单：没有 purchase:order:add 的（管理层、仓管）只看提醒（走查 T-120e64） */
const canCreate = useUserStore().hasPerm('purchase:order:add')
/** 品类线（RFC 013 §2）：生成的采购单都是这条线、供应商要做这条线；只有一条线的人不用选 */
const lines = useProductLines()
const line = ref<string | null>(lines.only.value)
const units = useDict('unit')
const materialTypes = useDict('material_type')

// 物料 SKU 固定在左边；物料类型、规格默认不显示，在"显示列"里勾
const cols = useColumns('reorder', [
  { key: 'supplier', label: '供应商' },
  { key: 'stock', label: '物料仓库存' },
  { key: 'transit', label: '在途' },
  { key: 'held', label: '已被占用' },
  { key: 'safety', label: '最小库存' },
  { key: 'gap', label: '差多少' },
  { key: 'qty', label: '补货量' },
  { key: 'price', label: '参考单价' },
  { key: 'drafts', label: '已开的备货单' },
  { key: 'materialType', label: '物料类型', hidden: true },
  { key: 'spec', label: '规格', hidden: true },
])

const rows = ref<EditableReorderRow[]>([])
const selected = ref<EditableReorderRow[]>([])
const loading = ref(false)
const submitting = ref(false)
const tableRef = ref<TableInstance>()
const batchRef = ref<{ run: (action: BatchAction<EditableReorderRow>) => Promise<void> }>()
const keyword = ref('')
const rowFilter = ref<'ALL' | 'NO_SUPPLIER'>('ALL')

const missingSupplierCount = computed(() => rows.value.filter((r) => !r.supplierIdInput).length)
const rowFilterOptions = computed(() => [
  { label: '全部', value: 'ALL' },
  { label: `缺供应商 ${missingSupplierCount.value}`, value: 'NO_SUPPLIER' },
])
const visibleRows = computed(() =>
  filterReorderRows(rows.value, { keyword: keyword.value, onlyMissingSupplier: rowFilter.value === 'NO_SUPPLIER' }),
)
const emptyText = computed(() => {
  if (!rows.value.length) return '没有低于最小库存的物料'
  return rowFilter.value === 'NO_SUPPLIER' && !keyword.value.trim() ? '当前没有缺供应商的行' : '没有符合条件的物料'
})

const loadRequest = useLatestRequest()
async function load() {
  const read = loadRequest.begin()
  loading.value = true
  try {
    const data = await read.run(() => reorderApi.list())
    if (!read.current()) return
    rows.value = data.map((r) => ({
      ...r,
      supplierIdInput: r.defaultSupplierId,
      supplierNameInput: r.defaultSupplierName,
      qtyInput: r.suggestQty,
    }))
    await nextTick()
    tableRef.value?.clearSelection()
    for (const row of rows.value) {
      if (row.openDrafts.length === 0 && row.supplierIdInput) {
        tableRef.value?.toggleRowSelection(row, true)
      }
    }
  } catch (error) {
    if (read.current()) throw error
  } finally {
    if (read.current()) loading.value = false
  }
}

onMounted(load)

async function onSupplierChange(row: EditableReorderRow) {
  const supplierId = row.supplierIdInput
  if (!supplierId) {
    row.supplierNameInput = null
    row.price = null
    return
  }
  const def = await purchaseApi.defaults({ supplierId, skuIds: [row.materialSkuId] })
  // 等返回的时候又换了一家：只认最后选的
  if (row.supplierIdInput === supplierId) row.price = def.lines[0]?.price ?? null
}

// ---------- 批量设供应商 ----------
const supplierDialogVisible = ref(false)
const supplierForm = reactive({ supplierId: null as string | null, supplierName: null as string | null })
const supplierGuard = useUnsavedChanges(supplierForm, supplierDialogVisible, {
  identity: () => {
    const ids = [...new Set(selected.value.map((r) => r.materialSkuId))].sort()
    return ids.length ? ids.join(',') : null
  },
})

function openSetSupplier() {
  if (!selected.value.length) return
  supplierForm.supplierId = null
  supplierForm.supplierName = null
  supplierGuard.markSaved()
  supplierDialogVisible.value = true
}

async function confirmSetSupplier() {
  const supplierId = supplierForm.supplierId
  const supplierName = supplierForm.supplierName
  if (!supplierId) {
    ElMessage.warning('先选供应商')
    return
  }
  supplierGuard.markSaved()
  supplierDialogVisible.value = false
  const skuIds = [...new Set(selected.value.map((r) => r.materialSkuId))]
  let priceBySku: Map<string, number | null> | null = null
  try {
    const def = await purchaseApi.defaults({ supplierId, skuIds })
    priceBySku = new Map(def.lines.map((d) => [d.materialSkuId, d.price ?? null]))
  } catch {
    // 取不到参考单价时仍先设上供应商
  }
  await batchRef.value?.run({
    label: '设供应商',
    skipConfirm: true,
    keepSelection: true,
    run: (row) => {
      row.supplierIdInput = supplierId
      row.supplierNameInput = supplierName
      if (priceBySku) row.price = priceBySku.get(row.materialSkuId) ?? null
      return Promise.resolve()
    },
  })
}

async function generateStockPos() {
  if (!companyId) { ElMessage.warning('请先设置默认主体，再重新打开补货页面'); return }
  if (!selected.value.length) {
    ElMessage.warning('先勾要补货的物料')
    return
  }
  if (lines.multi.value && !line.value) {
    ElMessage.warning('先选品类线：生成的采购单都是这条线')
    return
  }
  const items: ReorderPickItem[] = []
  for (const r of selected.value) {
    if (!r.supplierIdInput) {
      ElMessage.warning(`${r.skuCode} 还没选供应商`)
      return
    }
    if (!r.qtyInput || r.qtyInput <= 0) {
      ElMessage.warning(`${r.skuCode} 补货量要大于 0`)
      return
    }
    items.push({ materialSkuId: r.materialSkuId, supplierId: r.supplierIdInput, qty: r.qtyInput })
  }

  submitting.value = true
  try {
    const created = await purchaseApi.fromReorder(items, line.value, { companyId })
    ElMessage.success({
      message: h('span', [
        `按供应商拆成 ${created.length} 张备货采购单草稿：`,
        ...created.flatMap((c, i) => [
          i ? '、' : '',
          h(
            'a',
            {
              href: '#',
              class: 'msg-link',
              onClick: (ev: Event) => {
                ev.preventDefault()
                void router.push(`/purchases/${c.id}`)
              },
            },
            c.no,
          ),
        ]),
      ]),
      duration: 6000,
    })
    if (created.length === 1 && created[0]) {
      await router.push(`/purchases/${created[0].id}`)
    }
    // 生成过的行带上了"已开的备货单"：重新取，免得再生成一次
    await load()
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div>
    <PageHeader title="补货提醒" :back="{ label: '库存', to: '/stock' }">
      <template #actions>
        <LineSelect v-if="canCreate && lines.multi.value" v-model="line" class="line-select" placeholder="生成到哪条品类线" />
        <el-button :loading="loading" @click="load">重新取</el-button>
        <el-button
          v-perm="'purchase:order:add'"
          type="primary"
          :loading="submitting"
          :disabled="!selected.length"
          @click="generateStockPos"
        >
          生成备货采购单{{ selected.length ? `（${selected.length}）` : '' }}
        </el-button>
      </template>
    </PageHeader>

    <FilterBar v-model:keyword="keyword" placeholder="SKU 码、物料编码、名称、供应商" :columns="cols">
      <template #left>
        <el-segmented v-model="rowFilter" :options="rowFilterOptions" />
      </template>
    </FilterBar>

    <el-table
      ref="tableRef"
      v-loading="loading"
      :data="visibleRows"
      row-key="materialSkuId"
      scrollbar-always-on
      :empty-text="emptyText"
      @selection-change="selected = $event"
    >
      <el-table-column v-if="canCreate" type="selection" width="40" fixed="left" reserve-selection />
      <el-table-column label="物料 SKU" width="220" fixed="left">
        <template #default="{ row }">
          <div class="sku-cell">
            <router-link :to="`/materials/${row.materialId}`" class="code link">{{ row.skuCode }}</router-link>
            <span class="dim">{{ row.materialName }}<template v-if="row.colorName"> · {{ row.colorName }}</template></span>
          </div>
        </template>
      </el-table-column>
      <el-table-column v-if="cols.show.materialType" label="物料类型" width="96">
        <template #default="{ row }">{{ materialTypes.labelOf(row.materialType) }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.spec" label="规格" width="110">
        <template #default="{ row }">{{ row.spec ?? '—' }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.supplier" label="供应商" width="180" :show-overflow-tooltip="false">
        <template #default="{ row }">
          <SupplierSelect
            v-model="row.supplierIdInput"
            v-model:label="row.supplierNameInput"
            usage="BULK"
            :product-line="line"
            :placeholder="row.defaultSupplierId ? '选供应商' : '物料没设默认供应商'"
            @update:model-value="onSupplierChange(row as EditableReorderRow)"
          />
        </template>
      </el-table-column>
      <el-table-column v-if="cols.show.stock" label="物料仓库存" width="120" class-name="num" align="right">
        <template #default="{ row }">{{ formatQty(row.stockQty) }} {{ units.labelOf(row.stockUnit) }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.transit" label="在途" width="96" class-name="num" align="right">
        <template #default="{ row }">{{ formatQty(row.transitQty) }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.held" label="已被占用" width="96" class-name="num" align="right">
        <template #default="{ row }">{{ formatQty(row.heldQty) }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.safety" label="最小库存" width="96" class-name="num" align="right">
        <template #default="{ row }">{{ formatQty(row.safetyStock) }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.gap" label="差多少" width="104" class-name="num" align="right">
        <template #default="{ row }"><strong class="warn">{{ formatQty(row.gapQty) }}</strong></template>
      </el-table-column>
      <el-table-column v-if="cols.show.qty" label="补货量" width="150" class-name="num" align="right" :show-overflow-tooltip="false">
        <template #default="{ row }">
          <div class="qty-box">
            <el-input-number v-model="row.qtyInput" size="small" :min="0" :precision="3" :controls="false" />
            <span class="dim unit">{{ units.labelOf(row.purchaseUnit) }}</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column v-if="canSeeCost && cols.show.price" label="参考单价" width="96" class-name="num" align="right">
        <template #default="{ row }">{{ row.price == null ? '—' : formatPrice(row.price) }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.drafts" label="已开的备货单" min-width="200">
        <template #default="{ row }">
          <template v-if="(row as EditableReorderRow).openDrafts.length">
            <router-link
              v-for="d in (row as EditableReorderRow).openDrafts"
              :key="d.id"
              :to="`/purchases/${d.id}`"
              class="draft-chip code"
            >
              {{ d.no }}
              <StatusTag :tone="PURCHASE_STATUS[d.status].tone">{{ PURCHASE_STATUS[d.status].label }}</StatusTag>
            </router-link>
          </template>
          <span v-else class="dim">—</span>
        </template>
      </el-table-column>
    </el-table>

    <BatchBar
      v-if="canCreate"
      ref="batchRef"
      :rows="selected"
      :table="tableRef"
      unit="行"
      :row-name="(r: EditableReorderRow) => r.skuCode"
    >
      <template #default="{ running }">
        <el-button size="small" :disabled="running || submitting" @click="openSetSupplier">设供应商</el-button>
      </template>
    </BatchBar>

    <el-dialog
      v-model="supplierDialogVisible"
      :title="`设供应商（${selected.length} 行）`"
      width="min(440px, 94vw)"
      append-to-body
      :before-close="supplierGuard.beforeClose"
    >
      <p class="dim dialog-desc">换了供应商会重取单价。</p>
      <el-form label-position="top">
        <el-form-item label="供应商" required>
          <SupplierSelect
            v-model="supplierForm.supplierId"
            v-model:label="supplierForm.supplierName"
            usage="BULK"
            :product-line="line"
            placeholder="输入编码或名称搜索供应商"
            style="width: 100%"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="supplierDialogVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!supplierForm.supplierId" @click="confirmSetSupplier">设供应商</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.line-select {
  width: 160px;
}

.sku-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

/* 物料名太长：末尾省略号，鼠标移上去看全文（表格的"看全文"按文字的实际宽度判断，省略号不挡它） */
.sku-cell > span {
  overflow: hidden;
  text-overflow: ellipsis;
}

.link {
  color: var(--lm-accent);
  text-decoration: none;
}

.link:hover {
  text-decoration: underline;
}

.warn {
  color: var(--lm-pending-text);
}

.qty-box {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.qty-box :deep(.el-input-number--small) {
  width: 88px;
}

.unit {
  font-size: 12px;
}

.draft-chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-right: 6px;
  color: var(--lm-accent);
  text-decoration: none;
}

.dialog-desc {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.6;
}

:global(.msg-link) {
  color: inherit;
  font-weight: 600;
  text-decoration: underline;
}
</style>
