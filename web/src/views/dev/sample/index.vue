<script setup lang="ts">
import { computed, onActivated, onMounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { categoryApi } from '@/api/basic'
import { sampleApi } from '@/api/sample'
import DictSelect from '@/components/DictSelect.vue'
import FilterBar from '@/components/FilterBar.vue'
import FilterItem from '@/components/FilterItem.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import ThumbImage from '@/components/ThumbImage.vue'
import UserSelect from '@/components/UserSelect.vue'
import { useColumns } from '@/composables/useColumns'
import { useDict } from '@/composables/useDict'
import { useTable } from '@/composables/useTable'
import { useUserStore } from '@/stores/user'
import type { TreeNode } from '@/types/basic'
import { SAMPLE_STATUS, type SampleRow, type SampleStatus } from '@/types/sample'
import { businessToday } from '@/utils/businessDate'
import { formatDate } from '@/utils/format'
import SampleFormDialog from './SampleFormDialog.vue'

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
  { key: 'fabric', label: '面料说明' },
  { key: 'sampleDate', label: '打样日期' },
  { key: 'styles', label: '转出的款' },
  { key: 'patternMaker', label: '版师', hidden: true },
  { key: 'created', label: '建档人', hidden: true },
])
const STATUSES: SampleStatus[] = ['DEVELOPING', 'CONVERTED', 'ELIMINATED']
const STATUS_OPTIONS = [{ label: '全部', value: '' }, ...STATUSES.map((s) => ({ label: SAMPLE_STATUS[s].label, value: s }))]

const { query, page, size, pageSizes, list, total, loading, load, search } = useTable({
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

const formRef = ref<InstanceType<typeof SampleFormDialog>>()
</script>

<template>
  <div>
    <PageHeader sub="样衣的基础信息；定下来以后「转成款式」，一个样衣能转几个款">
      <template #actions>
        <el-button v-if="canEdit" type="primary" icon="Plus" @click="formRef?.open()">新建样衣</el-button>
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

    <el-table v-loading="loading" :data="list" row-key="id" row-class-name="clickable" scrollbar-always-on :empty-text="emptyText"
      @row-click="(row: SampleRow) => router.push(`/samples/${row.id}`)">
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
      <el-table-column v-if="cols.show.category" label="品类" prop="categoryName" min-width="90" />
      <el-table-column v-if="cols.show.season" label="年份季节" width="110">
        <template #default="{ row }">{{ seasonText(row as SampleRow) }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.designer" label="设计师" width="90">
        <template #default="{ row }">{{ (row as SampleRow).designerName ?? '—' }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.patternMaker" label="版师" width="90">
        <template #default="{ row }">{{ (row as SampleRow).patternMakerName ?? '—' }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.factory" label="打样工厂" min-width="120">
        <template #default="{ row }">{{ (row as SampleRow).sampleFactoryName ?? '—' }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.fabric" label="面料说明" min-width="160">
        <template #default="{ row }">{{ (row as SampleRow).fabricDesc ?? '' }}</template>
      </el-table-column>
      <el-table-column v-if="cols.show.sampleDate" label="打样日期" width="110" class-name="num">
        <template #default="{ row }">{{ (row as SampleRow).sampleDate ? formatDate((row as SampleRow).sampleDate) : '—' }}</template>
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
    </el-table>

    <el-pagination v-model:current-page="page" v-model:page-size="size" class="pagination" layout="total, sizes, prev, pager, next"
      :page-sizes="pageSizes" :total="total" />

    <SampleFormDialog ref="formRef" @saved="(id) => router.push(`/samples/${id}`)" />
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
