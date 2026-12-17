<script setup lang="ts">
import { isComposing } from '@/utils/ime'
import ThumbImage from '@/components/ThumbImage.vue'
import TableEmpty from '@/components/TableEmpty.vue'
import { computed, ref, shallowRef, watch } from 'vue'
import { categoryApi, materialApi, materialCategoryApi } from '@/api/basic'
import { styleApi } from '@/api/style'
import type { MaterialGroupPickRow, MaterialPickRow, TreeNode } from '@/types/basic'
import type { PageResult } from '@/types/system'
import { STYLE_STATUS, TECH_PACK_STATUS, type StylePickRow } from '@/types/style'
import { PAGE_SIZES, useTable } from '@/composables/useTable'
import { useDict } from '@/composables/useDict'
import { useLatestRequest } from '@/composables/useLatestRequest'
import { formatPrice } from '@/utils/format'
import { hasSeparator, MAX_CODES, pasteCodes } from '@/utils/keywords'
import { useFieldAccess } from '@/composables/useFieldAccess'
const { canSeeCost } = useFieldAccess()

/**
 * 从物料库里挑数据，一次勾多条（用户 11-14 定，原型 3e-pick.js 的 DataPick）：搜索 + 一级分类 + 分页。
 * 搜索框能一次查几个 SKU 码 / 物料编码 / 款号（空格、逗号隔开，或从 Excel 粘一列）：这时一页最多放 200 条，表头全选一次勾完。
 * 翻页、换分类、换关键字时已经勾的留着；have 里的（单上已经有的）灰掉不能再勾。
 * 点"加入"发出 pick（勾的行，按勾的先后），对话框自己关。每次打开都从头来。
 *
 *   <DataPick v-model="picking" kind="sku" :have="lines.map((l) => l.skuId)" @pick="addLines" />
 *
 * kind：sku = 物料 SKU（GET /api/materials/pick，启用物料的启用 SKU），have 是 SKU id；
 *       material = 物料（GET /api/materials/pick-groups，一个物料一行、带启用的 SKU，物料清单选料用，RFC 023 §15），have 是物料 id，
 *                  have 里的只标"已加"、照样能勾（同一块料能用在几个部位）；
 *       style = 款式（GET /api/styles/pick，启用的款式，按一级品类分组），have 是款式 id。
 * params：每次查询都带上的条件，如录加工价时 :params="{ includeDraft: true }"（草稿款式也列出来，名字后面标"草稿"）。
 * pick 发出的行按 kind 是 MaterialPickRow[]、MaterialGroupPickRow[] 或 StylePickRow[]，接的地方按自己的 kind 断言。
 * 加一种：SOURCES 加一项，模板里按 kind 加它的列，PickRow 加上它的行类型
 *
 * single：只挑一条（录价格选物料用）。点一行就换成这一行，表头没有"全选"，按钮叫"选定"，pick 发出的数组只有一条
 *
 *   <DataPick v-model="picking" kind="sku" single @pick="(rows) => choose(rows[0])" />
 *
 * 插槽 footer-extra：底部"加入"按钮左边放这次加入的附加选项（物料清单放"部位"，RFC 024 §5），值由用的地方自己管
 */
type PickRow = MaterialPickRow | MaterialGroupPickRow | StylePickRow
/** pick 发出的行，按 kind 是其中一种；接的地方按自己的 kind 断言 */
export type PickedRows = MaterialPickRow[] | MaterialGroupPickRow[] | StylePickRow[]
const props = withDefaults(
  defineProps<{ kind?: 'sku' | 'material' | 'style'; have?: string[]; single?: boolean; params?: Record<string, string | number | boolean> }>(),
  { kind: 'sku', have: () => [], single: false, params: () => ({}) },
)
const emit = defineEmits<{ pick: [rows: PickedRows] }>()
const visible = defineModel<boolean>({ required: true })

const SOURCES = {
  sku: {
    title: '从物料库选',
    noun: '物料',
    placeholder: '物料名称、编码、SKU 码、颜色、供应商货号',
    groups: materialCategoryApi.enabledTree,
    fetch: materialApi.pick,
    key: (row: PickRow) => (row as MaterialPickRow).skuId,
    repeatable: false,
  },
  material: {
    title: '从物料库选',
    noun: '物料',
    placeholder: '物料名称、编码、SKU 码、颜色、供应商货号',
    groups: materialCategoryApi.enabledTree,
    fetch: materialApi.pickGroups,
    key: (row: PickRow) => (row as MaterialGroupPickRow).materialId,
    repeatable: true,
  },
  style: {
    title: '从款式库选',
    noun: '款式',
    placeholder: '款号、名称、简称、品牌',
    groups: categoryApi.enabledTree,
    fetch: styleApi.pick,
    key: (row: PickRow) => (row as StylePickRow).id,
    repeatable: false,
  },
}
const source = computed(() => SOURCES[props.kind])

const units = useDict('unit')
const seasons = useDict('season')
const groups = shallowRef<TreeNode[]>([])
const { query, page, size, list, total, loading, error, load, search, cancel } = useTable({
  fetch: (params): Promise<PageResult<PickRow>> => source.value.fetch({ ...props.params, ...params }),
  query: { keyword: '', categoryId: undefined as string | undefined },
  immediate: false,
})
/** 勾了的：id → 行，Map 按勾的先后排 */
const chosen = ref(new Map<string, PickRow>())
const had = computed(() => new Set(props.have))

const groupRequest = useLatestRequest()
async function onOpen() {
  const read = groupRequest.begin()
  query.keyword = ''
  query.categoryId = undefined
  chosen.value = new Map()
  find()
  groups.value = []
  const sourceForOpen = source.value
  try {
    const result = await read.run(() => sourceForOpen.groups())
    if (read.current() && visible.value && source.value === sourceForOpen) groups.value = result
  } catch (error) { if (read.current()) throw error }
}

function pickGroup(id: string | undefined) {
  query.categoryId = id
  find()
}

/** 几个编码一起查（关键字里有分隔符）时一页放 100 条，好一次全选；改了条数由 useTable 的 watch 去查 */
function onPaste(event: ClipboardEvent) {
  pasteCodes(event, (value) => (query.keyword = value))
}

function find() {
  const want = hasSeparator(query.keyword) ? MAX_CODES : PAGE_SIZES[0]!
  if (size.value === want) {
    search()
  } else {
    size.value = want
    page.value = 1
  }
}

const keyOf = (row: PickRow) => source.value.key(row)
const rowKey = (row: PickRow) => String(keyOf(row))
const isHad = (row: PickRow) => had.value.has(keyOf(row))
/** 单上已有、不能再勾的（material 的已有只标"已加"，不锁） */
const isLocked = (row: PickRow) => !source.value.repeatable && isHad(row)
/** 这一页能勾的 */
const free = computed(() => list.value.filter((row) => !isLocked(row)))
const allOn = computed(() => free.value.length > 0 && free.value.every((row) => chosen.value.has(keyOf(row))))
const someOn = computed(() => free.value.some((row) => chosen.value.has(keyOf(row))))

function toggle(row: PickRow) {
  if (isLocked(row)) return
  const key = keyOf(row)
  if (props.single && !chosen.value.has(key)) chosen.value.clear()
  if (!chosen.value.delete(key)) chosen.value.set(key, row)
}

function toggleAll() {
  const on = allOn.value
  for (const row of free.value) {
    if (on) chosen.value.delete(keyOf(row))
    else chosen.value.set(keyOf(row), row)
  }
}

function confirm() {
  emit('pick', [...chosen.value.values()] as PickedRows)
  visible.value = false
}

const emptyText = computed(() =>
  query.keyword.trim() ? `没有匹配「${query.keyword.trim()}」的${source.value.noun}` : `这一类还没有启用的${source.value.noun}`,
)
const rowClass = ({ row }: { row: PickRow }) => (isLocked(row) ? 'is-had' : chosen.value.has(keyOf(row)) ? 'is-chosen' : '')
/** 物料一行的颜色：按 colorId 去重（多规格同色不重复画），最多 6 个色块，多了"等 n 个"；规格去重拼起来 */
const SWATCHES = 6
const colored = (row: MaterialGroupPickRow) => {
  const seen = new Set<string>()
  return row.skus.filter((k) => {
    if (!k.colorId || seen.has(k.colorId)) return false
    seen.add(k.colorId)
    return true
  })
}
const specsOf = (row: MaterialGroupPickRow) => [...new Set(row.skus.map((k) => k.spec).filter(Boolean))].join('、')
watch(visible, (on) => { if (!on) { cancel(); groupRequest.cancel() } })
watch(() => props.kind, () => { if (visible.value) void onOpen() })
</script>

<template>
  <el-dialog v-model="visible" :title="source.title" width="880px" append-to-body @open="onOpen">
    <el-input v-model="query.keyword" :placeholder="source.placeholder" clearable class="dpk-search" @keyup.enter="!isComposing($event) && find()" @clear="find" @paste="onPaste">
      <template #prefix><el-icon><Search /></el-icon></template>
    </el-input>
    <div class="dpk-chips" role="group" aria-label="分类">
      <button type="button" :class="{ on: query.categoryId === undefined }" @click="pickGroup(undefined)">全部</button>
      <button v-for="g in groups" :key="g.id" type="button" :class="{ on: query.categoryId === g.id }" @click="pickGroup(g.id)">
        {{ g.name }}
      </button>
    </div>

    <el-table v-loading="loading" :data="list" :row-key="rowKey" max-height="480" class="dpk-table" :row-class-name="rowClass" @row-click="toggle">
      <el-table-column width="44">
        <template v-if="!single" #header>
          <el-checkbox :model-value="allOn" :indeterminate="someOn && !allOn" :disabled="!free.length" aria-label="勾选这一页全部" @change="toggleAll" />
        </template>
        <template #default="{ row }">
          <span @click.stop>
            <el-checkbox :model-value="isLocked(row as PickRow) || chosen.has(keyOf(row as PickRow))" :disabled="isLocked(row as PickRow)" @change="toggle(row as PickRow)" />
          </span>
        </template>
      </el-table-column>
      <template v-if="kind === 'sku'">
        <el-table-column label="物料" min-width="260">
          <template #default="{ row }">
            <span class="dpk-item">
              <ThumbImage v-if="row.image" class="dpk-thumb" :src="row.image.thumbUrl" alt="" />
              <span v-else class="dpk-thumb" />
              <span class="dpk-text">
                <span class="dpk-title">
                  <span>{{ row.materialName }}</span>
                  <span v-if="(row as MaterialPickRow).supplierMatch" class="dpk-match">本供应商</span>
                </span>
                <small class="code">{{ row.skuCode }}<template v-if="isHad(row as MaterialPickRow)"> · 已在单上</template></small>
              </span>
            </span>
          </template>
        </el-table-column>
        <el-table-column label="分类" prop="categoryName" min-width="100" />
        <el-table-column label="颜色、规格" min-width="140">
          <template #default="{ row }">
            <span class="dpk-color">
              <span v-if="row.colorId" class="swatch" :style="{ background: row.colorHex ?? undefined }" />
              {{ [row.colorName, row.spec].filter(Boolean).join(' · ') || '—' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="单位" width="70">
          <template #default="{ row }">{{ units.labelOf(row.stockUnit) }}</template>
        </el-table-column>
        <el-table-column v-if="canSeeCost" label="单价" class-name="num" width="100">
          <template #default="{ row }">{{ row.price == null ? '—' : formatPrice(row.price) }}</template>
        </el-table-column>
      </template>
      <template v-else-if="kind === 'material'">
        <el-table-column label="物料" min-width="230">
          <template #default="{ row }">
            <span class="dpk-item">
              <ThumbImage v-if="row.image" class="dpk-thumb" :src="row.image.thumbUrl" alt="" />
              <span v-else class="dpk-thumb" />
              <span class="dpk-text">
                <span>{{ row.name }}</span>
                <small class="code">{{ row.code }}<span v-if="isHad(row as PickRow)" class="dpk-amber"> · 已加</span></small>
              </span>
            </span>
          </template>
        </el-table-column>
        <el-table-column label="分类" prop="categoryName" min-width="90" />
        <el-table-column label="颜色" min-width="130">
          <template #default="{ row }">
            <span class="dpk-color">
              <span v-for="k in colored(row as MaterialGroupPickRow).slice(0, SWATCHES)" :key="k.id" class="swatch"
                :title="`${k.colorCode ?? ''} ${k.colorName ?? ''}`" :style="{ background: k.colorHex ?? undefined }" />
              <span v-if="colored(row as MaterialGroupPickRow).length > SWATCHES" class="dpk-muted">等 {{ colored(row as MaterialGroupPickRow).length }} 个</span>
              <span v-else-if="!colored(row as MaterialGroupPickRow).length" class="dpk-muted">{{ row.skus.length }} 个 SKU</span>
            </span>
          </template>
        </el-table-column>
        <el-table-column label="规格" min-width="90">
          <template #default="{ row }">{{ specsOf(row as MaterialGroupPickRow) || '—' }}</template>
        </el-table-column>
        <el-table-column label="单位" width="60">
          <template #default="{ row }">{{ units.labelOf(row.unit) }}</template>
        </el-table-column>
        <el-table-column label="默认供应商" min-width="110">
          <template #default="{ row }">{{ row.defaultSupplierName ?? '—' }}</template>
        </el-table-column>
        <el-table-column v-if="canSeeCost" label="参考单价" class-name="num" width="90">
          <template #default="{ row }">{{ row.refPrice == null ? '—' : formatPrice(row.refPrice) }}</template>
        </el-table-column>
      </template>
      <template v-else-if="kind === 'style'">
        <el-table-column label="款式" min-width="230">
          <template #default="{ row }">
            <span class="dpk-item">
              <ThumbImage v-if="row.image" class="dpk-thumb" :src="row.image.thumbUrl" alt="" />
              <span v-else class="dpk-thumb" />
              <span class="dpk-text">
                <span>{{ row.name }}<template v-if="row.aliasName"> · {{ row.aliasName }}</template></span>
                <small class="code">{{ row.code }}<template v-if="isHad(row as StylePickRow)"> · 已在单上</template><span v-if="row.status === 'DRAFT'" class="dpk-amber"> · {{ STYLE_STATUS.DRAFT.label }}</span></small>
              </span>
            </span>
          </template>
        </el-table-column>
        <el-table-column label="品类" prop="categoryName" min-width="90" />
        <el-table-column label="季节" min-width="90">
          <template #default="{ row }">{{ row.year }} {{ seasons.labelOf(row.season) }}</template>
        </el-table-column>
        <el-table-column label="颜色" min-width="110">
          <template #default="{ row }">
            <span class="dpk-color">
              <span v-for="c in row.colors" :key="c.id" class="swatch" :title="`${c.code} ${c.name}`" :style="{ background: c.hex ?? undefined }" />
              <span v-if="!row.colors.length" class="dpk-muted">—</span>
            </span>
          </template>
        </el-table-column>
        <el-table-column label="生产资料包" width="96">
          <template #default="{ row }">
            <span :class="row.techPackStatus === 'PROD' ? 'dpk-muted' : 'dpk-amber'">
              {{ row.techPackStatus === 'PROD' ? TECH_PACK_STATUS.PROD.label : '未生效' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="吊牌价" class-name="num" width="90">
          <template #default="{ row }">{{ row.tagPrice == null ? '—' : formatPrice(row.tagPrice) }}</template>
        </el-table-column>
      </template>
      <template #empty><TableEmpty :error="error" :text="emptyText" @retry="load" /></template>
    </el-table>
    <el-pagination v-if="!error" v-model:current-page="page" :page-size="size" :total="total" layout="total, prev, pager, next" size="small" class="pagination" />

    <template #footer>
      <div class="dpk-foot">
        <span class="dpk-count">已选 <b>{{ chosen.size }}</b> 条</span>
        <el-button v-if="chosen.size" link type="primary" @click="chosen = new Map()">清空</el-button>
        <span class="dpk-gap" />
        <slot name="footer-extra" />
        <el-button @click="visible = false">取消</el-button>
        <el-button type="primary" :disabled="!chosen.size" @click="confirm">{{ single ? '选定' : `加入${chosen.size ? ` ${chosen.size} 条` : ''}` }}</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
/* 样子照原型的 .dpk-top / .dpk-chips：分类是一排小胶囊，选中的铜褐底 */
.dpk-search {
  margin-bottom: 10px;
}

.dpk-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  margin-bottom: 10px;
}

.dpk-chips button {
  padding: 3px 10px;
  border: 1px solid var(--lm-line);
  border-radius: 999px;
  background: var(--lm-paper);
  color: var(--lm-ink-2);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}

.dpk-chips button:hover {
  border-color: var(--lm-line-strong);
  color: var(--lm-ink);
}

.dpk-chips button.on {
  border-color: var(--lm-accent-line);
  background: var(--lm-accent-bg);
  color: var(--lm-accent-2);
  font-weight: 500;
}

.dpk-table :deep(.el-table__row) {
  cursor: pointer;
}

.dpk-table :deep(.el-table__row.is-chosen > td) {
  background: var(--lm-accent-bg);
}

.dpk-table :deep(.el-table__row.is-had) {
  color: var(--lm-muted);
  cursor: default;
}

.dpk-item {
  display: flex;
  align-items: center;
  gap: 8px;
}

.dpk-thumb {
  flex: none;
  width: 30px;
  height: 30px;
  object-fit: cover;
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius-sm);
  background: var(--lm-subtle);
}

.dpk-text {
  display: flex;
  flex-direction: column;
  line-height: 1.35;
}

.dpk-title {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.dpk-match {
  padding: 0 6px;
  font-size: 11px;
  font-weight: 500;
  line-height: 18px;
  color: var(--lm-accent-2);
  background: var(--lm-accent-bg);
  border: 1px solid var(--lm-accent-line);
  border-radius: 999px;
}

.dpk-text small {
  color: var(--lm-muted);
}

.dpk-color {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.swatch {
  width: 14px;
  height: 14px;
  border: 1px solid var(--lm-line);
  border-radius: 3px;
}

.dpk-muted {
  color: var(--lm-muted);
}

.dpk-amber {
  color: var(--lm-pending-text);
}

.dpk-foot {
  display: flex;
  width: 100%;
  align-items: center;
  gap: 8px;
}

.dpk-count {
  color: var(--lm-muted);
}

.dpk-count b {
  color: var(--lm-ink);
}

.dpk-gap {
  flex: 1;
}
</style>
