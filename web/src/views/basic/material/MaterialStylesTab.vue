<script setup lang="ts">
import { computed } from 'vue'
import { materialApi } from '@/api/basic'
import StatusTag from '@/components/StatusTag.vue'
import TableEmpty from '@/components/TableEmpty.vue'
import ThumbImage from '@/components/ThumbImage.vue'
import { useTable } from '@/composables/useTable'
import type { MaterialStyleRow } from '@/types/basic'

const props = defineProps<{
  materialId: string
}>()

const { query, page, size, pageSizes, list, total, loading, error, load, search } = useTable({
  fetch: ({ keyword, page, size }) =>
    materialApi.styles(props.materialId, {
      page,
      size,
      keyword: keyword?.trim() || undefined,
    }),
  query: { keyword: '' },
})

const emptyText = computed(() =>
  query.keyword.trim() ? '没有符合条件的款式，请调整关键字或清空搜索' : '暂未在任何款式的资料包中使用',
)
</script>

<template>
  <div>
    <div class="bar">
      <el-input
        v-model="query.keyword"
        class="kw"
        size="small"
        clearable
        prefix-icon="Search"
        placeholder="款号、款名，空格隔开可查多个款号"
        @keyup.enter="search"
        @clear="search"
      />
      <el-button size="small" @click="search">搜索</el-button>
      <span v-if="total > 0" class="dim small">共 {{ total }} 条</span>
    </div>

    <el-table
      v-loading="loading"
      :data="list"
      :row-key="(row: MaterialStyleRow) => `${row.styleId}-${row.packId}`"
      scrollbar-always-on
    >
      <el-table-column label="主图" width="68" :show-overflow-tooltip="false">
        <template #default="{ row }">
          <ThumbImage v-if="(row as MaterialStyleRow).image" :src="(row as MaterialStyleRow).image!.thumbUrl" alt="" class="thumb" loading="lazy" />
          <span v-else class="thumb blank" />
        </template>
      </el-table-column>
      <el-table-column label="款号" width="140">
        <template #default="{ row }">
          <router-link :to="`/styles/${(row as MaterialStyleRow).styleId}?tab=techpack`" class="code link">
            {{ (row as MaterialStyleRow).styleCode }}
          </router-link>
        </template>
      </el-table-column>
      <el-table-column label="款名" prop="styleName" min-width="160" />
      <el-table-column label="资料包版本" width="110" class-name="num">
        <template #default="{ row }">生产 V{{ (row as MaterialStyleRow).packVersion }}</template>
      </el-table-column>
      <el-table-column label="状态" width="96">
        <template #default="{ row }">
          <StatusTag :tone="(row as MaterialStyleRow).packStatus === 'EFFECTIVE' ? 'done' : 'pending'">
            {{ (row as MaterialStyleRow).packStatus === 'EFFECTIVE' ? '已生效' : '草稿' }}
          </StatusTag>
        </template>
      </el-table-column>
      <el-table-column label="用在几行" width="100" class-name="num" align="right">
        <template #default="{ row }">{{ (row as MaterialStyleRow).usedRows }} 行</template>
      </el-table-column>
      <template #empty><TableEmpty :error="error" :text="emptyText" @retry="load" /></template>
    </el-table>

    <el-pagination
      v-if="!error && total > 0"
      v-model:current-page="page"
      v-model:page-size="size"
      class="pagination"
      layout="total, sizes, prev, pager, next"
      :page-sizes="pageSizes"
      :total="total"
    />
  </div>
</template>

<style scoped>
.bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.kw {
  width: 280px;
}

.small {
  font-size: 12px;
}

.thumb {
  display: block;
  width: 34px;
  height: 34px;
  object-fit: cover;
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius-sm);
}

.thumb.blank {
  background: var(--lm-subtle);
}

.link {
  color: var(--lm-accent);
  text-decoration: none;
}

.link:hover {
  text-decoration: underline;
}
</style>
