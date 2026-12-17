<script setup lang="ts">
import { computed, onActivated, onMounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type TableColumnCtx, type TableInstance } from 'element-plus'
import { categoryApi } from '@/api/basic'
import { sampleApi } from '@/api/sample'
import BatchBar from '@/components/BatchBar.vue'
import BatchReasonDialog from '@/components/BatchReasonDialog.vue'
import type { BatchAction } from '@/components/batchBar'
import DictSelect from '@/components/DictSelect.vue'
import FilterBar from '@/components/FilterBar.vue'
import FilterItem from '@/components/FilterItem.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import ThumbImage from '@/components/ThumbImage.vue'
import TableEmpty from '@/components/TableEmpty.vue'
import UserSelect from '@/components/UserSelect.vue'
import { useColumns } from '@/composables/useColumns'
import { useDict } from '@/composables/useDict'
import { useTable } from '@/composables/useTable'
import { useUserStore } from '@/stores/user'
import type { TreeNode } from '@/types/basic'
import { SAMPLE_STATUS, type SampleRow, type SampleStatus } from '@/types/sample'
import { businessToday } from '@/utils/businessDate'
import { nextNewPath } from '@/utils/newTab'

/**
 * 开发 › 样衣（/samples，RFC 021，PRD §6.3）：研发打样精简版，只记样衣的基础信息；定下来的点进详情「转成款式」。
 * 关键字也查转出的款号（?keyword= 从款式详情的「样衣编号」点过来）
 */
const route = useRoute()
const router = useRouter()
const user = useUserStore()
const seasons = useDict('season')
const canEdit = computed(() => user.hasPerm('dev:sample:edit'))

const cols = useColumns('samples', [
  { key: 'category', label: '品类' },
  { key: 'season', label: '年份季节' },
  { key: 'designer', label: '设计师' },
  { key: 'factory', label: '打样工厂' },
  { key: 'styles', label: '转出的款' },
  { key: 'patternMaker', label: '版师', hidden: true },
  { key: 'created', label: '建档人', hidden: true },
])
const STATUSES: SampleStatus[] = ['DEVELOPING', 'CONVERTED', 'ELIMINATED']
const STATUS_OPTIONS = [{ label: '全部', value: '' }, ...STATUSES.map((s) => ({ label: SAMPLE_STATUS[s].label, value: s }))]

const { query, page, size, pageSizes, list, total, loading, error, load, search } = useTable({
  normalize: ({ statusTab, ...rest }) => ({ ...rest, status: statusTab ? [statusTab] : undefined }),
  fetch: sampleApi.page,
  query: {
    keyword: typeof route.query.keyword === 'string' ? route.query.keyword : '',
    statusTab: '' as SampleStatus | '',
    categoryId: undefined as string | undefined,
    year: undefined as number | undefined,
    season: '',
    designerId: undefined as string | undefined,
    mine: false,
  },
})

const categories = shallowRef<TreeNode[]>([])
const categoryOptions = computed(() => {
  const map = (nodes: TreeNode[] = []): { value: string; label: string; children: unknown[] }[] =>
    nodes.map((n) => ({ value: n.id, label: n.name, children: map(n.children) }))
  return map(categories.value)
})
const categoryName = computed(() => {
  const find = (nodes: TreeNode[] = []): string | undefined => {
    for (const n of nodes) {
      if (n.id === query.categoryId) return n.name
      const hit = find(n.children)
      if (hit) return hit
    }
    return undefined
  }
  return query.categoryId === undefined ? '' : (find(categories.value) ?? '已选')
})
const designerName = ref<string | null>(null)
const thisYear = Number(businessToday().slice(0, 4))
const YEARS = Array.from({ length: 6 }, (_, i) => thisYear + 2 - i)
const seasonText = (row: SampleRow) => `${row.year} ${seasons.labelOf(row.season)}`

const filtered = computed(() => !!(query.keyword.trim() || query.statusTab || query.categoryId || query.year || query.season || query.designerId))
const emptyText = computed(() => {
  if (filtered.value) return '没有符合条件的样衣：换个状态，或者清空筛选'
  if (query.mine) return '还没有你建的、你设计的样衣，切到「全部」看所有人的'
  return canEdit.value ? '还没有样衣：点右上角「新建样衣」' : '还没有样衣'
})

onMounted(async () => {
  categories.value = await categoryApi.enabledTree()
})
let activated = false
onActivated(() => {
  if (activated) void load()
  activated = true
})

// 页签开着时从款式详情的「样衣编号」点过来：换成新的关键字再查
watch(
  () => route.query.keyword,
  (kw) => {
    if (route.path !== '/samples' || typeof kw !== 'string' || kw === query.keyword) return
    query.keyword = kw
    search()
  },
)

function onRowClick(row: SampleRow, column: TableColumnCtx<SampleRow> | null) {
  if (column?.type !== 'selection') void router.push(`/samples/${row.id}`)
}

// ---------- 勾选与批量 ----------
const tableRef = ref<TableInstance>()
const batchRef = ref<{ run: (action: BatchAction<SampleRow>) => Promise<void> }>()
const selected = ref<SampleRow[]>([])

const batchActions: BatchAction<SampleRow>[] = [
  {
    label: '删除',
    perm: 'dev:sample:edit',
    danger: true,
    can: (r) => r.styleCount === 0,
    confirm: '删除后无法恢复，关联图片和操作记录将一并删除。已转出款式的样衣将跳过。',
    run: (r, o) => sampleApi.remove(r.id, o),
  },
]

const eliminateVisible = ref(false)
const canEliminate = (r: SampleRow) => r.status !== 'ELIMINATED'
const eliminableCount = computed(() => selected.value.filter(canEliminate).length)
const eliminateSkippedCount = computed(() => selected.value.length - eliminableCount.value)
const eliminateDesc = computed(
  () =>
    `淘汰后样衣状态变为已淘汰，已转出的款式不受影响，后续仍可恢复。${eliminateSkippedCount.value ? `另外 ${eliminateSkippedCount.value} 件已处于淘汰状态，将跳过。` : ''}`,
)

function openEliminate() {
  if (!eliminableCount.value) {
    ElMessage.warning(`选中的 ${selected.value.length} 件当前都不能淘汰`)
    return
  }
  eliminateVisible.value = true
}

function confirmEliminate(reason: string) {
  void batchRef.value?.run({
    label: '淘汰',
    can: canEliminate,
    skipConfirm: true,
    run: (r, o) => sampleApi.eliminate(r.id, { version: r.version, reason }, o),
  })
}

</script>

<template>
  <div>
    <PageHeader sub="样衣的基础信息；定下来以后「转成款式」，一个样衣能转几个款">
      <template #actions>
        <el-button v-if="canEdit" type="primary" icon="Plus" @click="router.push(nextNewPath('/samples/new'))">新建样衣</el-button>
      </template>
    </PageHeader>

    <FilterBar v-model:keyword="query.keyword" placeholder="样衣编号、名称、面料、转出的款号" :columns="cols" @search="search">
      <template #left>
        <el-segmented v-model="query.statusTab" :options="STATUS_OPTIONS" @change="search" />
      </template>
      <FilterItem label="品类" :text="categoryName" @clear="query.categoryId = undefined">
        <el-tree-select v-model="query.categoryId" :data="categoryOptions" check-strictly filterable clearable default-expand-all
          placeholder="全部品类（含下级）" :value-on-clear="undefined" />
      </FilterItem>
      <FilterItem label="年份" :text="query.year ? String(query.year) : ''" @clear="query.year = undefined">
        <el-select v-model="query.year" filterable clearable placeholder="全部年份" :value-on-clear="undefined">
          <el-option v-for="y in YEARS" :key="y" :label="String(y)" :value="y" />
        </el-select>
      </FilterItem>
      <FilterItem label="季节" :text="seasons.labelOf(query.season)" @clear="query.season = ''">
        <DictSelect v-model="query.season" type="season" clearable placeholder="全部季节" />
      </FilterItem>
      <FilterItem label="设计师" :text="query.designerId ? (designerName ?? '已选') : ''" @clear="query.designerId = undefined">
        <UserSelect v-model="query.designerId" v-model:label="designerName" clearable placeholder="全部设计师" />
      </FilterItem>
      <template #right>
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
      @selection-change="selected = $event"
      @row-click="onRowClick"
    >
      <el-table-column v-if="canEdit" type="selection" width="40" fixed="left" reserve-selection />
      <el-table-column label="样衣编号" width="150" fixed="left">
        <template #default="{ row }">
          <span class="name">
            <ThumbImage v-if="(row as SampleRow).image" :src="(row as SampleRow).image!.thumbUrl" alt="" class="thumb" loading="lazy" />
            <span v-else class="thumb blank" />
            <span class="code">{{ (row as SampleRow).code }}</span>
          </span>
        </template>
      </el-table-column>
      <el-table-column label="名称" prop="name" min-width="160" />
      <el-table-column v-if="cols.show.category" label="品类" prop="categoryName" width="90" />
      <el-table-column v-if="cols.show.season" label="年份季节" width="110">
        <template #default="{ row }">{{ seasonText(row as SampleRow) }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.designer" label="设计师" width="90">
        <template #default="{ row }">{{ (row as SampleRow).designerName ?? '—' }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.patternMaker" label="版师" width="90">
        <template #default="{ row }">{{ (row as SampleRow).patternMakerName ?? '—' }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.factory" label="打样工厂" width="120">
        <template #default="{ row }">{{ (row as SampleRow).sampleFactoryName ?? '—' }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.styles" label="转出的款" width="90" class-name="num" align="right">
        <template #default="{ row }">{{ (row as SampleRow).styleCount || '—' }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.created" label="建档人" width="90">
        <template #default="{ row }">{{ (row as SampleRow).createByName ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="96" fixed="right">
        <template #default="{ row }">
          <StatusTag :tone="SAMPLE_STATUS[(row as SampleRow).status].tone">{{ SAMPLE_STATUS[(row as SampleRow).status].label }}</StatusTag>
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
      :actions="batchActions"
      unit="件"
      :row-name="(r: SampleRow) => `${r.code} ${r.name}`"
      @done="load"
    >
      <template #before="{ running }">
        <el-button size="small" :disabled="running" @click="openEliminate">淘汰</el-button>
      </template>
    </BatchBar>

    <BatchReasonDialog
      v-model="eliminateVisible"
      :draft-identity="selected.filter(canEliminate).map((r) => r.id).sort().join(',')"
      :title="`淘汰 ${eliminableCount} 件样衣`"
      :description="eliminateDesc"
      label="淘汰原因"
      placeholder="填写淘汰原因，例如面料成本偏高"
      confirm-text="淘汰"
      @confirm="confirmEliminate"
    />

  </div>
</template>

<style scoped>
.name {
  display: inline-flex;
  gap: 8px;
  align-items: center;
}

.thumb {
  flex: none;
  width: 28px;
  height: 28px;
  object-fit: cover;
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius-sm);
}

.thumb.blank {
  background: var(--lm-greige-2);
}
</style>
