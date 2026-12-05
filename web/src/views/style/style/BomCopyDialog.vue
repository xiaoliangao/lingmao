<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { styleApi } from '@/api/style'
import { techPackApi } from '@/api/techpack'
import { useDict } from '@/composables/useDict'
import { useLatestRequest } from '@/composables/useLatestRequest'
import { useUserStore } from '@/stores/user'
import type { StylePickRow } from '@/types/style'
import { PACK_STATUS, packName, type BomItem, type TechPackDetail, type TechPackOverview } from '@/types/techpack'
import { formatPrice } from '@/utils/format'
import { readStorage, writeStorage } from '@/utils/safeStorage'
import { BOM_OWNER_SHORT, useBomOwner } from './bomOwner'
import {
  pickDefaultCopyPackId,
  pushRecentStyle,
  specSegments,
  type RecentCopyStyle,
} from './bomTable'

/**
 * 从别的款复制物料（RFC 030 §5）：
 * - 选款（远程搜索款号/款名，最近复制过的 5 个款排前面，按用户 id 存 localStorage；不列当前款自己）
 * - 选版本（默认最新生效版，没有就草稿；可下拉切换）
 * - 勾几行追加（无该块权限的行灰掉不能勾；已有物料标"已加"但仍可勾）
 */
const visible = defineModel<boolean>({ required: true })

const props = defineProps<{
  currentStyleId: string
  existingMaterialIds: string[]
}>()

const emit = defineEmits<{
  copy: [payload: { styleId: string; styleCode: string; styleName: string; rows: BomItem[] }]
}>()

const user = useUserStore()
const bomParts = useDict('bom_part')
const units = useDict('unit')
const { ownerOf, canFill } = useBomOwner()

const styleReq = useLatestRequest()
const overviewReq = useLatestRequest()
const packReq = useLatestRequest()

const recentKey = () => `lingmao-bom-copy-recent:${location.host}:${user.info?.id ?? 'anonymous'}`

function loadRecent(): RecentCopyStyle[] {
  try {
    const raw: unknown = JSON.parse(readStorage(recentKey()) ?? '[]')
    if (!Array.isArray(raw)) return []
    return raw
      .filter(
        (x): x is RecentCopyStyle =>
          Boolean(x) &&
          typeof x === 'object' &&
          typeof (x as RecentCopyStyle).id === 'string' &&
          typeof (x as RecentCopyStyle).code === 'string' &&
          typeof (x as RecentCopyStyle).name === 'string',
      )
      .filter((x) => x.id !== props.currentStyleId)
      .slice(0, 5)
  } catch {
    return []
  }
}

function recordRecent(entry: RecentCopyStyle) {
  const next = pushRecentStyle(loadRecent(), entry, 5)
  writeStorage(recentKey(), JSON.stringify(next))
  recentStyles.value = next.filter((x) => x.id !== props.currentStyleId)
}

const recentStyles = ref<RecentCopyStyle[]>([])
const styleQuery = ref('')
const remoteStyles = ref<StylePickRow[]>([])
const loadingStyles = ref(false)
const selectedStyleId = ref<string>('')
const selectedStyleInfo = ref<RecentCopyStyle | null>(null)

const loadingOverview = ref(false)
const overview = ref<TechPackOverview | null>(null)
const selectedPackId = ref<string>('')

const loadingPack = ref(false)
const sourcePack = ref<TechPackDetail | null>(null)
const pickedIds = ref<Set<string>>(new Set())

let searchTimer: ReturnType<typeof setTimeout> | undefined

const existingSet = computed(() => new Set(props.existingMaterialIds))

const shownRecent = computed(() => {
  const kw = styleQuery.value.trim().toLowerCase()
  return recentStyles.value.filter(
    (s) =>
      s.id !== props.currentStyleId &&
      (!kw || s.code.toLowerCase().includes(kw) || s.name.toLowerCase().includes(kw)),
  )
})

const otherRemoteStyles = computed(() => {
  const recentIds = new Set(shownRecent.value.map((s) => s.id))
  return remoteStyles.value.filter((s) => s.id !== props.currentStyleId && !recentIds.has(s.id))
})

const sourceRows = computed(() => sourcePack.value?.bomItems ?? [])
const sourceSizes = computed(() => sourcePack.value?.sizes ?? [])

function canPickRow(row: BomItem): boolean {
  return canFill(ownerOf(row.materialType))
}

const selectableRows = computed(() => sourceRows.value.filter(canPickRow))
const allPicked = computed(
  () => selectableRows.value.length > 0 && selectableRows.value.every((r) => pickedIds.value.has(r.id)),
)
const somePicked = computed(
  () => selectableRows.value.some((r) => pickedIds.value.has(r.id)) && !allPicked.value,
)
const pickedRows = computed(() => sourceRows.value.filter((r) => pickedIds.value.has(r.id) && canPickRow(r)))

function resetAll() {
  clearTimeout(searchTimer)
  styleReq.cancel()
  overviewReq.cancel()
  packReq.cancel()
  styleQuery.value = ''
  selectedStyleId.value = ''
  selectedStyleInfo.value = null
  overview.value = null
  selectedPackId.value = ''
  sourcePack.value = null
  pickedIds.value = new Set()
  loadingStyles.value = false
  loadingOverview.value = false
  loadingPack.value = false
}

function onOpen() {
  resetAll()
  recentStyles.value = loadRecent()
  void fetchStyles('')
}

function onClosed() {
  resetAll()
}

onBeforeUnmount(() => {
  clearTimeout(searchTimer)
})

async function fetchStyles(kw: string) {
  const read = styleReq.begin()
  loadingStyles.value = true
  try {
    const res = await read.run(() =>
      styleApi.pick({ page: 1, size: 20, keyword: kw || undefined, includeDraft: true }),
    )
    if (!read.current()) return
    remoteStyles.value = res.list.filter((s) => s.id !== props.currentStyleId)
  } catch {
    if (read.current()) remoteStyles.value = []
  } finally {
    if (read.current()) loadingStyles.value = false
  }
}

function onStyleQuery(query: string) {
  styleQuery.value = query
  clearTimeout(searchTimer)
  searchTimer = setTimeout(() => {
    void fetchStyles(query.trim())
  }, 200)
}

async function selectStyle(id: string | undefined) {
  overviewReq.cancel()
  packReq.cancel()
  overview.value = null
  selectedPackId.value = ''
  sourcePack.value = null
  pickedIds.value = new Set()

  if (!id) {
    selectedStyleId.value = ''
    selectedStyleInfo.value = null
    return
  }

  selectedStyleId.value = id
  const hitRecent = recentStyles.value.find((s) => s.id === id)
  const hitRemote = remoteStyles.value.find((s) => s.id === id)
  selectedStyleInfo.value = hitRecent
    ? { ...hitRecent }
    : hitRemote
      ? { id: hitRemote.id, code: hitRemote.code, name: hitRemote.name }
      : { id, code: '', name: '' }

  const read = overviewReq.begin()
  loadingOverview.value = true
  try {
    const ov = await read.run(() => techPackApi.overview(id))
    if (!read.current()) return
    overview.value = ov
    const defId = pickDefaultCopyPackId(ov.packs)
    if (defId) {
      selectedPackId.value = defId
      void loadPackDetail(defId)
    }
  } catch {
    if (read.current()) overview.value = null
  } finally {
    if (read.current()) loadingOverview.value = false
  }
}

async function loadPackDetail(packId: string) {
  if (!packId) {
    sourcePack.value = null
    pickedIds.value = new Set()
    return
  }
  const read = packReq.begin()
  loadingPack.value = true
  pickedIds.value = new Set()
  try {
    const detail = await read.run(() => techPackApi.get(packId))
    if (!read.current()) return
    sourcePack.value = detail
    if (selectedStyleInfo.value && !selectedStyleInfo.value.code) {
      selectedStyleInfo.value = { id: detail.styleId, code: detail.styleCode, name: detail.styleName }
    }
  } catch {
    if (read.current()) sourcePack.value = null
  } finally {
    if (read.current()) loadingPack.value = false
  }
}

function toggleRow(row: BomItem) {
  if (!canPickRow(row)) return
  const next = new Set(pickedIds.value)
  if (next.has(row.id)) next.delete(row.id)
  else next.add(row.id)
  pickedIds.value = next
}

function toggleAll(checked: boolean | string | number) {
  if (checked) pickedIds.value = new Set(selectableRows.value.map((r) => r.id))
  else pickedIds.value = new Set()
}

function rowClass({ row }: { row: BomItem }): string {
  if (!canPickRow(row)) return 'is-no-perm'
  return pickedIds.value.has(row.id) ? 'is-picked' : ''
}

function usageLabel(row: BomItem): string {
  if (row.usageMode === 'BY_SIZE') return '分码'
  if (row.usageQty == null) return '—'
  const u = units.labelOf(row.unit)
  return u ? `${formatPrice(row.usageQty)} ${u}` : formatPrice(row.usageQty)
}

function specLabel(row: BomItem): string {
  return specSegments(row, sourceSizes.value).text
}

function confirm() {
  const pack = sourcePack.value
  if (!pack || !pickedRows.value.length) return
  const entry: RecentCopyStyle = {
    id: pack.styleId,
    code: selectedStyleInfo.value?.code || pack.styleCode,
    name: selectedStyleInfo.value?.name || pack.styleName,
  }
  recordRecent(entry)
  emit('copy', {
    styleId: entry.id,
    styleCode: entry.code,
    styleName: entry.name,
    rows: pickedRows.value,
  })
  visible.value = false
}

const emptyText = computed(() => {
  if (!selectedStyleId.value) return '先选一个款式'
  if (loadingOverview.value || loadingPack.value) return '加载中…'
  if (overview.value && !overview.value.packs.length) return '这个款还没有资料包'
  return '这一版没有物料'
})
</script>

<template>
  <el-dialog
    v-model="visible"
    title="从别的款复制物料"
    width="min(820px, 94vw)"
    append-to-body
    @open="onOpen"
    @closed="onClosed"
  >
    <div class="copy-bar">
      <el-select
        :model-value="selectedStyleId || undefined"
        filterable
        remote
        reserve-keyword
        clearable
        :remote-method="onStyleQuery"
        :loading="loadingStyles"
        placeholder="搜索款号或款名"
        class="copy-style-sel"
        @update:model-value="selectStyle"
      >
        <el-option-group v-if="shownRecent.length" label="最近复制过">
          <el-option
            v-for="s in shownRecent"
            :key="`r-${s.id}`"
            :value="s.id"
            :label="`${s.code} ${s.name}`"
          >
            <span class="opt-row"><span class="code">{{ s.code }}</span><span>{{ s.name }}</span></span>
          </el-option>
        </el-option-group>
        <el-option-group v-if="otherRemoteStyles.length" label="款式">
          <el-option
            v-for="s in otherRemoteStyles"
            :key="s.id"
            :value="s.id"
            :label="`${s.code} ${s.name}`"
          >
            <span class="opt-row"><span class="code">{{ s.code }}</span><span>{{ s.name }}</span></span>
          </el-option>
        </el-option-group>
      </el-select>

      <el-select
        v-if="overview?.packs.length"
        v-model="selectedPackId"
        filterable
        placeholder="选版本"
        class="copy-ver-sel"
        @change="loadPackDetail"
      >
        <el-option
          v-for="p in overview.packs"
          :key="p.id"
          :value="p.id"
          :label="`${packName(p)} · ${PACK_STATUS[p.status].label}`"
        />
      </el-select>
    </div>

    <div v-if="recentStyles.length && !selectedStyleId" class="copy-recent">
      <span class="dim">最近：</span>
      <button
        v-for="s in recentStyles"
        :key="s.id"
        type="button"
        class="recent-chip"
        @click="selectStyle(s.id)"
      >
        <span class="code">{{ s.code }}</span> {{ s.name }}
      </button>
    </div>

    <el-table
      v-loading="loadingOverview || loadingPack"
      :data="sourceRows"
      row-key="id"
      max-height="380"
      class="copy-table"
      :row-class-name="rowClass"
      :empty-text="emptyText"
      @row-click="toggleRow"
    >
      <el-table-column width="42" :show-overflow-tooltip="false">
        <template #header>
          <el-checkbox
            :model-value="allPicked"
            :indeterminate="somePicked"
            :disabled="!selectableRows.length"
            aria-label="全选"
            @change="toggleAll"
          />
        </template>
        <template #default="{ row }">
          <span :title="canPickRow(row as BomItem) ? undefined : '你没有这一块的权限'" @click.stop>
            <el-checkbox
              :model-value="pickedIds.has((row as BomItem).id)"
              :disabled="!canPickRow(row as BomItem)"
              :aria-label="`勾选 ${(row as BomItem).materialName}`"
              @change="toggleRow(row as BomItem)"
            />
          </span>
        </template>
      </el-table-column>
      <el-table-column label="部位" width="96">
        <template #default="{ row }">{{ bomParts.labelOf((row as BomItem).part) || '—' }}</template>
      </el-table-column>
      <el-table-column label="物料" min-width="210">
        <template #default="{ row }">
          <span class="code">{{ (row as BomItem).materialCode }}</span>
          {{ (row as BomItem).materialName }}
          <span v-if="existingSet.has((row as BomItem).materialId)" class="copy-have">已加</span>
        </template>
      </el-table-column>
      <el-table-column label="分块" width="110">
        <template #default="{ row }">
          <span>{{ BOM_OWNER_SHORT[ownerOf((row as BomItem).materialType)] }}</span>
          <span v-if="!canPickRow(row as BomItem)" class="dim small" title="你没有这一块的权限"> · 无权限</span>
        </template>
      </el-table-column>
      <el-table-column label="规格" min-width="120">
        <template #default="{ row }">{{ specLabel(row as BomItem) }}</template>
      </el-table-column>
      <el-table-column label="用量" width="96" class-name="num" align="right">
        <template #default="{ row }">{{ usageLabel(row as BomItem) }}</template>
      </el-table-column>
    </el-table>

    <template #footer>
      <div class="copy-foot">
        <span class="dim small">颜色、尺码按当前款对齐，单价重新取当前款现价</span>
        <span class="gap" />
        <el-button @click="visible = false">取消</el-button>
        <el-button type="primary" :disabled="!pickedRows.length" @click="confirm">
          追加 {{ pickedRows.length }} 行
        </el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.copy-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 10px;
}

.copy-style-sel {
  flex: 1;
  min-width: 240px;
}

.copy-ver-sel {
  width: 170px;
}

.opt-row {
  display: inline-flex;
  gap: 8px;
  align-items: center;
}

.copy-recent {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  margin-bottom: 10px;
  font-size: 12px;
}

.recent-chip {
  padding: 3px 10px;
  font: inherit;
  color: var(--lm-ink-2);
  cursor: pointer;
  background: var(--lm-paper);
  border: 1px solid var(--lm-line);
  border-radius: 99px;
  transition: border-color 0.12s var(--lm-ease), background 0.12s var(--lm-ease);
}

.recent-chip:hover {
  color: var(--lm-accent-2);
  background: var(--lm-accent-bg);
  border-color: var(--lm-accent-line);
}

.copy-table :deep(.el-table__row) {
  cursor: pointer;
}

.copy-table :deep(.el-table__row.is-picked > td) {
  background: var(--lm-accent-bg);
}

.copy-table :deep(.el-table__row.is-no-perm) {
  color: var(--lm-disabled);
  cursor: not-allowed;
}

.copy-have {
  padding: 0 5px;
  margin-left: 6px;
  font-size: 11px;
  line-height: 17px;
  color: var(--lm-pending-text);
  background: var(--lm-pending-bg);
  border: 1px solid var(--lm-pending-line);
  border-radius: 99px;
}

.copy-foot {
  display: flex;
  gap: 8px;
  align-items: center;
  width: 100%;
}

.gap {
  flex: 1;
}

.small {
  font-size: 12px;
}
</style>
