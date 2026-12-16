<script setup lang="ts">
import { useLatestRequest } from '@/composables/useLatestRequest'
import { routeId } from '@/utils/entityId'
import { computed, h, nextTick, onActivated, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox, type TableInstance } from 'element-plus'
import { mrpApi as mrpApiBase, purchaseApi as purchaseApiBase } from '@/api/purchase'
import BatchBar from '@/components/BatchBar.vue'
import type { BatchAction } from '@/components/batchBar'
import BlankState from '@/components/BlankState.vue'
import DocLogList from '@/components/DocLogList.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import DocAttachments from '@/components/doc/DocAttachments.vue'
import { useUserStore } from '@/stores/user'
import DocNoticesBanner from '@/components/doc/DocNoticesBanner.vue'
import DocRefs from '@/components/doc/DocRefs.vue'
import MoreActions, { type MoreItem } from '@/components/doc/MoreActions.vue'
import { isItem, reloadOnConflict, showSilentError } from '@/components/doc/docUtils'
import { useDict } from '@/composables/useDict'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { useTabsStore } from '@/stores/tabs'
import type { FileVO } from '@/types/system'
import { MRP_CLOSE_REASON_LABEL, MRP_LOG_ACTION, MRP_STATUS, type MrpAction, type MrpCalcDetail, type MrpItem } from '@/types/purchase'
import { ErrorCode } from '@/utils/errorCodes'
import { formatDate, formatMoney, formatPrice, formatQty } from '@/utils/format'
import { ApiError } from '@/utils/request'
import { confirmRemove, orNull } from '@/views/basic/common'
import { bindCompanyApi } from '@/utils/companyScope'
import { useFieldAccess } from '@/composables/useFieldAccess'
const { canSeeCost } = useFieldAccess()
const mrpApi = bindCompanyApi(mrpApiBase, () => detail.value?.companyId)
const purchaseApi = bindCompanyApi(purchaseApiBase, () => detail.value?.companyId)

/**
 * 算料单详情（/mrp/:id，docs/api/03 §1.4、§3.2、§4）。
 * - 页头：确认、生成采购单（对勾的行）；重新算料、关闭、删除在"更多"里
 * - 草稿里改格子：失焦调 updateItem，用返回的整张换掉（version 也换）；已确认的只有供应商能换（这一行还没转完）
 * - 改格子排队调（后一次用前一次返回的 version，连改两格不报 1002）；换掉整张以后勾选按行 id 留着（RFC 027）
 * - 勾选以后底部批量条「设供应商」：选一次，对能换供应商的行逐条调；做完留着勾，接着生成采购单；"缺供应商 N"分段只看没选、不是合作中的
 * - 确认（或生成采购单时自动确认）回 1000"可用量已变化"（RFC 026 §4）：弹窗说为什么、给"重新算料"；黄条留着，
 *   黄条在时"确认""生成采购单"灰掉（再点也是同一个错，12-04 试用时连点了 5 次）
 * - 生成采购单前先在前端拦：勾的行里没选供应商、供应商不是合作中的，标红这几行
 * - "本次用在途""赶不上的在途"点了展开那一行，看用的是哪几张采购单
 * - 1002（别人刚改过、有了重新算料的草稿）：重新取详情
 */
const route = useRoute()
const router = useRouter()
const tabs = useTabsStore()

const id = routeId(route.params.id)
const path = route.path
const units = useDict('unit')

const detail = ref<MrpCalcDetail | null>(null)
const notFound = ref(false)
const working = ref(false)
const remark = ref('')
const tableRef = ref<TableInstance>()
const batchRef = ref<{ run: (action: BatchAction<MrpItem>) => Promise<void> }>()
const selected = ref<MrpItem[]>([])
const bottomTab = ref<'refs' | 'logs'>('refs')
const logRef = ref<InstanceType<typeof DocLogList>>()
const refsRef = ref<InstanceType<typeof DocRefs>>()
/** 确认时后端说可用量变了：出黄条让人重新算料 */
const staleAvail = ref(false)
/** 生成采购单前拦下来的行（没选供应商、供应商不是合作中），标红 */
const badRowIds = ref<Set<string>>(new Set())

const can = (a: MrpAction) => detail.value?.actions.includes(a) ?? false
const isDraft = computed(() => detail.value?.status === 'DRAFT' && can('edit'))
/** 备注、附件要 purchase:mrp:edit（后端兜底 403）：跟单只能看自己订单的算料单（11-22），不出能改的框（走查 T-7d453c） */
const canEditSide = useUserStore().hasPerm('purchase:mrp:edit')
const supplierEditable = (row: MrpItem) => can('edit') && detail.value?.status !== 'CLOSED' && row.convertedQty < row.suggestQty
const canSelect = computed(() => can('toPurchase') || can('edit'))
const canCheck = (row: MrpItem) => (can('toPurchase') && row.canConvert) || supplierEditable(row)

const purchaseRows = computed(() => detail.value?.items.filter((i) => i.block === 'PURCHASE') ?? [])
const factoryRows = computed(() => detail.value?.items.filter((i) => i.block === 'FACTORY') ?? [])

const isMissingSupplier = (row: MrpItem) => row.canConvert && (!row.supplierId || (!!row.supplierStatus && row.supplierStatus !== 'ACTIVE'))
const rowFilter = ref<'ALL' | 'NO_SUPPLIER'>('ALL')
const missingSupplierCount = computed(() => purchaseRows.value.filter(isMissingSupplier).length)
const rowFilterOptions = computed(() => [
  { label: '全部', value: 'ALL' },
  { label: `缺供应商 ${missingSupplierCount.value}`, value: 'NO_SUPPLIER' },
])
const visiblePurchaseRows = computed(() => (rowFilter.value === 'NO_SUPPLIER' ? purchaseRows.value.filter(isMissingSupplier) : purchaseRows.value))
const purchaseEmptyText = computed(() => (rowFilter.value === 'NO_SUPPLIER' ? '当前没有缺供应商的行' : '没有要自购的料'))

/** 替换 detail 后按行 id 保留勾选（用最新行对象替换旧引用，去掉已不存在或不能再勾选的行） */
async function syncSelection() {
  const keptIds = new Set(selected.value.map((r) => r.id))
  if (!keptIds.size) return
  await nextTick()
  const table = tableRef.value
  if (!table) return
  table.clearSelection()
  for (const row of purchaseRows.value) {
    if (keptIds.has(row.id) && canCheck(row)) {
      table.toggleRowSelection(row, true)
    }
  }
}

/** 改行串行队列：连改两格时后一次等待前一次返回的新 version，避免并发 1002 */
let cellQueue: Promise<void> = Promise.resolve()
function runSerial<T>(fn: () => Promise<T>): Promise<T> {
  const next = cellQueue.then(fn, fn)
  cellQueue = next.then(() => undefined, () => undefined)
  return next
}

const detailRequest = useLatestRequest()
async function load() {
  const read = detailRequest.begin()
  try {
    const d = await read.run(() => mrpApi.get(id))
    if (!read.current()) return
    detail.value = d
    remark.value = d.remark ?? ''
    tabs.rename(path, `算料 ${d.no}`)
    await syncSelection()
  } catch (e) {
    if (!read.current()) return
    if (e instanceof ApiError && e.code === 404) notFound.value = true
    else throw e
  }
}

async function refresh() {
  await load()
  logRef.value?.reload()
  refsRef.value?.reload()
}

onMounted(load)
let activated = false
onActivated(() => {
  if (!activated) {
    activated = true
    return
  }
  if (!notFound.value) void refresh()
})

/** 别的动作出错：1002 重新取，别的照常抛（消息 request.ts 弹过了） */
function onActionError(e: unknown) {
  if (reloadOnConflict(e, refresh)) return
  throw e
}

const isStale = (e: unknown) => e instanceof ApiError && e.code === ErrorCode.BIZ && e.message.includes('可用量已变化')
const STALE_TEXT = '算好以后，库存、在途或别的算料单变了（比如有新的采购单审核了），这张的数已经不准，要按现在的数重新算一遍，才能确认、生成采购单。'

/** 确认、生成采购单静默调的出错：可用量变了弹窗问要不要重新算料，别的照常弹消息、1002 重新取 */
async function onSilentActionError(e: unknown) {
  if (!(e instanceof ApiError)) throw e
  if (!isStale(e)) {
    showSilentError(e)
    reloadOnConflict(e, refresh)
    return
  }
  staleAvail.value = true
  if (!can('recalc')) {
    await ElMessageBox.alert(`${STALE_TEXT}你没有重新算料的权限，请有权限的人来算。`, '可用量变了', { confirmButtonText: '知道了' }).catch(() => undefined)
    return
  }
  try {
    await ElMessageBox.confirm(h('div', [h('p', STALE_TEXT), h('p', '重新算料以后，手改过的格子都按新算的来。')]), '可用量变了，要重新算料', {
      confirmButtonText: '重新算料',
      cancelButtonText: '先不算',
    })
  } catch {
    return
  }
  await recalc({ confirmed: true })
}

// ---------- 改格子、删行、备注 ----------
async function saveRemark() {
  await cellQueue
  const d = detail.value
  if (!d || d.status === 'CLOSED') return
  const next = orNull(remark.value)
  if (next === d.remark) return
  try {
    await mrpApi.updateRemark(id, { version: d.version, remark: next })
    await load()
  } catch (e) {
    onActionError(e)
  }
}

type CellField = 'supplierId' | 'useStockQty' | 'useTransitQty' | 'suggestQty'

function saveCell(row: MrpItem, field: CellField, value: string | number | null) {
  const itemId = row.id
  void runSerial(async () => {
    const d = detail.value
    if (!d) return
    const fresh = d.items.find((i) => i.id === itemId)
    if (!fresh) return
    try {
      detail.value = await mrpApi.updateItem(id, itemId, {
        version: d.version,
        supplierId: field === 'supplierId' ? (value as string | null) : fresh.supplierId,
        useStockQty: field === 'useStockQty' ? ((value as number | null) ?? 0) : fresh.useStockQty,
        useTransitQty: field === 'useTransitQty' ? ((value as number | null) ?? 0) : fresh.useTransitQty,
        suggestQty: field === 'suggestQty' ? ((value as number | null) ?? 0) : fresh.suggestQty,
      })
      badRowIds.value.delete(itemId)
      await syncSelection()
      logRef.value?.reload()
    } catch {
      // 超上限（400）、1002：消息弹过了，格子回到后端的数
      await load()
    }
  })
}

function onSupplierChange(row: MrpItem, supplierId: string | null | undefined) {
  const next = supplierId ?? null
  if (next === row.supplierId) return
  row.supplierId = next
  saveCell(row, 'supplierId', next)
}

async function removeLine(row: MrpItem) {
  if (!detail.value) return
  await confirmRemove(`删掉 ${row.skuCode}`, '这种料这次不自购（比如改成厂购）才删；删了以后重新算料会再算出来。')
  await runSerial(async () => {
    const d = detail.value
    if (!d) return
    try {
      detail.value = await mrpApi.removeItem(id, row.id, d.version)
      await syncSelection()
      ElMessage.success(`删掉了 ${row.skuCode}`)
    } catch (e) {
      onActionError(e)
    }
  })
}

// ---------- 批量设供应商 ----------
const supplierDialogVisible = ref(false)
const supplierForm = reactive({ supplierId: null as string | null, supplierName: null as string | null })
const supplierGuard = useUnsavedChanges(supplierForm, supplierDialogVisible, {
  identity: () => {
    const ids = selected.value.filter(supplierEditable).map((r) => r.id).sort()
    return ids.length ? ids.join(',') : null
  },
})
const editableSelectedCount = computed(() => selected.value.filter(supplierEditable).length)
const skippedSupplierCount = computed(() => selected.value.length - editableSelectedCount.value)

function openSetSupplier() {
  if (!editableSelectedCount.value) {
    ElMessage.warning(`选中的 ${selected.value.length} 行当前都不能修改供应商`)
    return
  }
  supplierForm.supplierId = null
  supplierForm.supplierName = null
  supplierGuard.markSaved()
  supplierDialogVisible.value = true
}

function confirmSetSupplier() {
  const supplierId = supplierForm.supplierId
  if (!supplierId) {
    ElMessage.warning('请选择供应商')
    return
  }
  supplierGuard.markSaved()
  supplierDialogVisible.value = false
  void batchRef.value?.run({
    label: '设供应商',
    can: supplierEditable,
    skipConfirm: true,
    keepSelection: true,
    run: (row, options) =>
      runSerial(async () => {
        const d = detail.value
        if (!d) return
        const fresh = d.items.find((i) => i.id === row.id)
        if (!fresh) throw new Error('该行已不存在，请刷新页面')
        detail.value = await mrpApi.updateItem(
          id,
          fresh.id,
          {
            version: d.version,
            supplierId,
            useStockQty: fresh.useStockQty,
            useTransitQty: fresh.useTransitQty,
            suggestQty: fresh.suggestQty,
          },
          options,
        )
        badRowIds.value.delete(fresh.id)
      }),
  })
}

async function onBatchDone() {
  await syncSelection()
  logRef.value?.reload()
}

// ---------- 确认、重新算料、关闭、删除 ----------
async function confirmCalc() {
  await cellQueue
  const d = detail.value
  if (!d) return
  working.value = true
  try {
    await mrpApi.confirm(id, { version: d.version }, { silent: true })
    staleAvail.value = false
    ElMessage.success(`${d.no} 确认了：用的库存、在途算占着了`)
    await refresh()
  } catch (e) {
    working.value = false
    await onSilentActionError(e)
  } finally {
    working.value = false
  }
}

/** confirmed：可用量变了的弹窗里已经问过了，不再问一遍 */
async function recalc(opts?: { confirmed?: boolean }) {
  await cellQueue
  const d = detail.value
  if (!d) return
  if (d.status === 'DRAFT' && !opts?.confirmed) {
    try {
      await ElMessageBox.confirm('按现在的订单、库存、在途重算这一张，手改过的数都不要了。', `重新算料 ${d.no}`, {
        confirmButtonText: '重新算料',
        cancelButtonText: '取消',
      })
    } catch {
      return
    }
  }
  working.value = true
  try {
    const res = await mrpApi.recalc(id, { version: d.version })
    staleAvail.value = false
    if (res.id !== id) {
      ElMessage.success(`另算了一张 ${res.no}：那张确认后这张自动关闭`)
      await router.push(`/mrp/${res.id}`)
    } else {
      ElMessage.success('重新算好了')
      await refresh()
    }
  } catch (e) {
    onActionError(e)
  } finally {
    working.value = false
  }
}

async function closeCalc() {
  await cellQueue
  const d = detail.value
  if (!d) return
  try {
    await ElMessageBox.confirm('关闭后它占着的库存、在途放出来给别的单用，不能再生成采购单；已经生成的采购单不受影响。', `关闭 ${d.no}`, {
      confirmButtonText: '关闭',
      cancelButtonText: '取消',
      confirmButtonClass: 'el-button--danger',
    })
  } catch {
    return
  }
  try {
    await mrpApi.close(id, { version: d.version })
    ElMessage.success(`${d.no} 关闭了`)
    await refresh()
  } catch (e) {
    onActionError(e)
  }
}

async function removeCalc() {
  const d = detail.value
  if (!d) return
  await confirmRemove(`删除 ${d.no}`, '草稿删除后找不回来，订单不受影响，随时可以再算。')
  await mrpApi.remove(id)
  ElMessage.success(`已删除 ${d.no}`)
  await router.push('/mrp')
  tabs.close(path, '/mrp')
}

type MoreCommand = 'recalc' | 'close' | 'remove'
const moreItems = computed(() => {
  const items: (MoreItem<MoreCommand> | false)[] = [
    can('recalc') && { command: 'recalc', label: '重新算料' },
    can('close') && { command: 'close', label: '关闭', danger: true },
    can('remove') && { command: 'remove', label: '删除', danger: true },
  ]
  return items.filter(isItem)
})

function onMore(command: MoreCommand) {
  if (command === 'recalc') void recalc()
  else if (command === 'close') void closeCalc()
  else void removeCalc()
}

// ---------- 生成采购单 ----------
async function toPurchase() {
  await cellQueue
  const d = detail.value
  if (!d) return
  const byId = new Map(purchaseRows.value.map((r) => [r.id, r]))
  const picked = selected.value.map((r) => byId.get(r.id)).filter((r): r is MrpItem => !!r && r.canConvert)
  if (!picked.length) {
    ElMessage.warning('先勾要买的行')
    return
  }
  const bad = picked.filter((r) => !r.supplierId || (r.supplierStatus && r.supplierStatus !== 'ACTIVE'))
  badRowIds.value = new Set(bad.map((r) => r.id))
  if (bad.length) {
    ElMessage.warning(`${bad.map((r) => r.skuCode).join('、')}：还没选供应商，或者供应商不是合作中，先换一家`)
    return
  }
  working.value = true
  try {
    const created = await purchaseApi.fromMrp({ calcId: id, itemIds: picked.map((r) => r.id), version: d.version }, { silent: true })
    tableRef.value?.clearSelection()
    ElMessage.success({
      message: h('span', [
        `按供应商拆成 ${created.length} 张采购单草稿：`,
        ...created.flatMap((c, i) => [
          i ? '、' : '',
          h('a', { href: '#', class: 'msg-link', onClick: (ev: Event) => (ev.preventDefault(), void router.push(`/purchases/${c.id}`)) }, `打开 ${c.no}`),
        ]),
      ]),
      duration: 6000,
    })
    bottomTab.value = 'refs'
    await refresh()
  } catch (e) {
    working.value = false
    await onSilentActionError(e)
  } finally {
    working.value = false
  }
}

const rowClass = ({ row }: { row: MrpItem }) => (badRowIds.value.has(row.id) || (row.canConvert && !row.supplierId) ? 'bad-row' : '')

// ---------- 展开：本次用在途、赶不上的在途 ----------
function toggleExpand(row: MrpItem) {
  tableRef.value?.toggleRowExpansion(row)
}

/** 需求变化：多了绿、少了红（03 §1.4） */
const diffClass = (qty: number) => (qty > 0 ? 'up' : qty < 0 ? 'down' : '')

// ---------- 侧栏、页签（script 里定义，模板里不写引用 import 的箭头函数） ----------
const loadNotices = () => mrpApi.notices(id)
const handleNotice = (noticeId: string, text: string | null) => mrpApi.handleNotice(id, noticeId, text)
const loadRefs = () => mrpApi.references(id)
const loadLogs = () => mrpApi.logs(id)
const loadFiles = () => mrpApi.attachments(id)
const saveFiles = (files: FileVO[]) => mrpApi.replaceAttachments(id, files)
const LOG_STATUSES = Object.fromEntries(Object.entries(MRP_STATUS).map(([k, v]) => [k, v.label]))
</script>

<template>
  <div>
    <PageHeader :title="detail?.no ?? '算料单'" :back="{ label: '算料', to: '/mrp' }">
      <template v-if="detail" #title>
        <StatusTag :tone="MRP_STATUS[detail.status].tone">{{ MRP_STATUS[detail.status].label }}</StatusTag>
        <span v-if="detail.closeReason" class="dim small">{{ MRP_CLOSE_REASON_LABEL[detail.closeReason] }}</span>
      </template>
      <template v-if="detail" #actions>
        <el-button v-if="can('confirm')" :loading="working" :disabled="staleAvail" @click="confirmCalc">确认</el-button>
        <el-button v-if="can('toPurchase')" type="primary" :loading="working" :disabled="!selected.length || staleAvail" @click="toPurchase">
          生成采购单{{ selected.length ? `（${selected.length}）` : '' }}
        </el-button>
        <MoreActions :items="moreItems" @command="onMore" />
      </template>
    </PageHeader>

    <BlankState v-if="notFound" title="这张算料单不存在，可能已经删了">
      <el-button @click="router.push('/mrp')">回算料列表</el-button>
    </BlankState>

    <div v-else-if="detail" class="page detail">
      <div class="body">
        <DocNoticesBanner :pending-count="detail.pendingNotices" :load="loadNotices" :handle="handleNotice" @handled="refresh">
          <template #actions>
            <el-button v-if="can('recalc')" size="small" :loading="working" @click="recalc()">重新算料</el-button>
          </template>
        </DocNoticesBanner>

        <div v-if="staleAvail" class="warn-bar">
          <span>可用量变了（有采购单审核、别的算料单确认，或库存变了），这张的数不准了：重新算料以后才能确认、生成采购单</span>
          <el-button v-if="can('recalc')" size="small" :loading="working" @click="recalc()">重新算料</el-button>
        </div>
        <div v-if="detail.nextCalcId" class="warn-bar">
          <span>已经重新算料成 <router-link :to="`/mrp/${detail.nextCalcId}`" class="code">{{ detail.nextCalcNo }}</router-link>（草稿），那张确认后这张自动关闭</span>
        </div>

        <p class="sub">
          <template v-for="o in detail.orders" :key="o.orderId">
            <router-link v-if="o.canOpen" :to="`/orders/${o.orderId}`" class="code">{{ o.orderNo }}</router-link>
            <span v-else class="code">{{ o.orderNo }}</span>
          </template>
          <span class="code dim">{{ detail.styleCodes.join('、') }}</span>
          <span>要料 {{ detail.needDate ? formatDate(detail.needDate) : '—' }}</span>
          <span v-if="canSeeCost" class="num">预计 {{ formatMoney(detail.estAmount) }} · 已转采购 {{ formatMoney(detail.convertedAmount) }}</span>
          <span v-if="detail.prevCalcId">由 <router-link :to="`/mrp/${detail.prevCalcId}`" class="code">{{ detail.prevCalcNo }}</router-link> 重新算料</span>
        </p>

        <section v-if="detail.diff" class="panel">
          <div class="panel-head">和上一张比</div>
          <p v-if="!detail.diff.length" class="panel-body dim">需求没变</p>
          <el-table v-else :data="detail.diff" row-key="materialSkuId">
            <el-table-column label="物料" min-width="220">
              <template #default="{ row }"><span class="code">{{ row.skuCode }}</span> {{ row.materialName }}</template>
            </el-table-column>
            <el-table-column label="上一张需求" width="110" class-name="num" align="right">
              <template #default="{ row }">{{ formatQty(row.fromNeedQty) }}</template>
            </el-table-column>
            <el-table-column label="这一张需求" width="110" class-name="num" align="right">
              <template #default="{ row }">{{ formatQty(row.toNeedQty) }}</template>
            </el-table-column>
            <el-table-column label="变化" width="120" class-name="num" align="right">
              <template #default="{ row }">
                <span :class="diffClass(row.diffQty)">{{ row.diffQty > 0 ? '+' : '' }}{{ formatQty(row.diffQty) }} {{ units.labelOf(row.stockUnit) }}</span>
              </template>
            </el-table-column>
          </el-table>
        </section>

        <section class="panel">
          <div class="panel-head">
            <span>自购<span class="dim head-sub">{{ purchaseRows.length }} 种</span></span>
            <span v-if="missingSupplierCount > 0 || rowFilter === 'NO_SUPPLIER'" class="acts">
              <el-segmented v-model="rowFilter" size="small" :options="rowFilterOptions" />
            </span>
          </div>
          <el-table ref="tableRef" :data="visiblePurchaseRows" row-key="id" scrollbar-always-on :row-class-name="rowClass" :empty-text="purchaseEmptyText" @selection-change="selected = $event">
            <el-table-column v-if="canSelect" type="selection" width="40" fixed="left" reserve-selection :selectable="canCheck" />
            <el-table-column type="expand" width="1" fixed="left" class-name="expand-hidden">
              <template #default="{ row }">
                <div class="expand">
                  <div>
                    <h5>本次用在途</h5>
                    <table v-if="(row as MrpItem).transitUses.length" class="mini">
                      <thead><tr><th>采购单</th><th>预计到货</th><th class="num">用</th><th class="num">已到</th></tr></thead>
                      <tbody>
                        <tr v-for="t in (row as MrpItem).transitUses" :key="t.purchaseItemId">
                          <td><router-link v-if="t.canOpen" :to="`/purchases/${t.purchaseOrderId}`" class="code">{{ t.purchaseNo }}</router-link><span v-else class="code">{{ t.purchaseNo }}</span></td>
                          <td class="num">{{ t.eta ? formatDate(t.eta) : '—' }}</td>
                          <td class="num">{{ formatQty(t.qty) }}</td>
                          <td class="num">{{ formatQty(t.arrivedQty) }}</td>
                        </tr>
                      </tbody>
                    </table>
                    <p v-else class="dim">没用在途</p>
                  </div>
                  <div>
                    <h5>赶不上的在途</h5>
                    <table v-if="(row as MrpItem).lateTransits.length" class="mini">
                      <thead><tr><th>采购单</th><th>预计到货</th><th class="num">还能用</th></tr></thead>
                      <tbody>
                        <tr v-for="t in (row as MrpItem).lateTransits" :key="t.purchaseItemId">
                          <td><router-link v-if="t.canOpen" :to="`/purchases/${t.purchaseOrderId}`" class="code">{{ t.purchaseNo }}</router-link><span v-else class="code">{{ t.purchaseNo }}</span></td>
                          <td class="num">{{ t.eta ? formatDate(t.eta) : '—' }}</td>
                          <td class="num">{{ formatQty(t.freeQty) }}</td>
                        </tr>
                      </tbody>
                    </table>
                    <p v-else class="dim">没有</p>
                  </div>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="物料" min-width="210" fixed="left">
              <template #default="{ row }">
                <span class="code">{{ row.skuCode }}</span>
                <div class="dim small">{{ row.materialName }}<template v-if="row.colorName"> · {{ row.colorName }}</template></div>
              </template>
            </el-table-column>
            <el-table-column label="供应商" width="170">
              <template #default="{ row }">
                <SupplierSelect
                  v-if="supplierEditable(row as MrpItem)"
                  :model-value="row.supplierId"
                  :label="row.supplierName"
                  usage="BULK"
                  :product-line="detail?.productLine"
                  size="small"
                  placeholder="选供应商"
                  @update:model-value="onSupplierChange(row as MrpItem, $event)"
                />
                <span v-else-if="row.supplierName">{{ row.supplierName }}</span>
                <span v-else class="danger">没选</span>
                <div v-if="row.supplierStatus && row.supplierStatus !== 'ACTIVE'" class="danger small">供应商不是合作中</div>
              </template>
            </el-table-column>
            <el-table-column label="毛需求" width="84" class-name="num" align="right">
              <template #default="{ row }">{{ formatQty(row.grossQty) }}</template>
            </el-table-column>
            <el-table-column label="备料比" width="70" class-name="num" align="right">
              <template #default="{ row }">{{ formatQty(row.reservePct) }}%</template>
            </el-table-column>
            <el-table-column label="需求" width="110" class-name="num" align="right">
              <template #default="{ row }">{{ formatQty(row.needQty) }} <span class="dim">{{ units.labelOf(row.stockUnit) }}</span></template>
            </el-table-column>
            <el-table-column label="可用库存" width="84" class-name="num" align="right">
              <template #default="{ row }">{{ formatQty(row.availStockQty) }}</template>
            </el-table-column>
            <el-table-column label="本次用库存" width="104" class-name="num" align="right">
              <template #default="{ row }">
                <el-input-number
                  v-if="isDraft"
                  v-model="row.useStockQty"
                  size="small"
                  :min="0"
                  :max="Math.min(row.availStockQty, row.needQty)"
                  :precision="3"
                  :controls="false"
                  @change="(v: number | undefined) => saveCell(row as MrpItem, 'useStockQty', v ?? 0)"
                />
                <template v-else>{{ formatQty(row.useStockQty) }}</template>
              </template>
            </el-table-column>
            <el-table-column label="可用在途" width="84" class-name="num" align="right">
              <template #default="{ row }">{{ formatQty(row.availTransitQty) }}</template>
            </el-table-column>
            <el-table-column label="本次用在途" :width="isDraft ? 144 : 104" class-name="num" align="right">
              <template #default="{ row }">
                <!-- 草稿也能看用的是哪几张采购单，确认前好核对（走查 T-693633） -->
                <span v-if="isDraft" class="transit-edit">
                  <el-input-number
                    v-model="row.useTransitQty"
                    size="small"
                    :min="0"
                    :max="Math.min(row.availTransitQty, Math.max(0, row.needQty - row.useStockQty))"
                    :precision="3"
                    :controls="false"
                    @change="(v: number | undefined) => saveCell(row as MrpItem, 'useTransitQty', v ?? 0)"
                  />
                  <button v-if="(row as MrpItem).transitUses.length" type="button" class="link-btn" @click="toggleExpand(row as MrpItem)">哪几张</button>
                </span>
                <button v-else type="button" class="link-btn" :disabled="!(row as MrpItem).transitUses.length" @click="toggleExpand(row as MrpItem)">
                  {{ formatQty(row.useTransitQty) }}
                </button>
              </template>
            </el-table-column>
            <el-table-column label="赶不上的在途" width="96" class-name="num" align="right">
              <template #default="{ row }">
                <button v-if="row.lateTransitQty > 0" type="button" class="link-btn warn" @click="toggleExpand(row as MrpItem)">{{ formatQty(row.lateTransitQty) }}</button>
                <span v-else class="dim">0</span>
              </template>
            </el-table-column>
            <el-table-column label="净需求" width="84" class-name="num" align="right">
              <template #default="{ row }">{{ formatQty(row.netQty) }}</template>
            </el-table-column>
            <el-table-column label="建议采购" width="140" class-name="num" align="right">
              <template #default="{ row }">
                <!-- 输入框定宽，后面的单位放得下（走查 T-33e438：原来输入框右边被切） -->
                <el-input-number
                  v-if="isDraft"
                  v-model="row.suggestQty"
                  class="suggest-input"
                  size="small"
                  :min="row.convertedQty"
                  :precision="3"
                  :controls="false"
                  @change="(v: number | undefined) => saveCell(row as MrpItem, 'suggestQty', v ?? 0)"
                />
                <strong v-else>{{ formatQty(row.suggestQty) }}</strong>
                <span class="dim"> {{ units.labelOf(row.purchaseUnit) }}</span>
              </template>
            </el-table-column>
            <el-table-column v-if="canSeeCost" label="参考单价" width="84" class-name="num" align="right">
              <template #default="{ row }">{{ row.refPrice == null ? '—' : formatPrice(row.refPrice) }}</template>
            </el-table-column>
            <el-table-column v-if="canSeeCost" label="预计金额" width="96" class-name="num" align="right">
              <template #default="{ row }">{{ row.estAmount == null ? '—' : formatMoney(row.estAmount) }}</template>
            </el-table-column>
            <el-table-column label="已转采购" width="84" class-name="num" align="right">
              <template #default="{ row }">{{ formatQty(row.convertedQty) }}</template>
            </el-table-column>
            <el-table-column label="齐料" width="104" align="right">
              <template #default="{ row }">
                <StatusTag v-if="row.shortQty <= 0" tone="done">齐</StatusTag>
                <span v-else class="warn num">差 {{ formatQty(row.shortQty) }}</span>
              </template>
            </el-table-column>
            <el-table-column v-if="isDraft" label="" width="72" align="right" :show-overflow-tooltip="false">
              <template #default="{ row }">
                <el-button v-if="row.convertedQty === 0" link type="danger" size="small" @click="removeLine(row as MrpItem)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </section>

        <section v-if="factoryRows.length" class="panel">
          <div class="panel-head">厂购<span class="dim head-sub">只看，不采购</span></div>
          <el-table :data="factoryRows" row-key="id">
            <el-table-column label="物料" min-width="220">
              <template #default="{ row }"><span class="code">{{ row.skuCode }}</span> {{ row.materialName }}</template>
            </el-table-column>
            <el-table-column label="毛需求" width="110" class-name="num" align="right">
              <template #default="{ row }">{{ formatQty(row.grossQty) }} {{ units.labelOf(row.stockUnit) }}</template>
            </el-table-column>
            <el-table-column label="需求" width="110" class-name="num" align="right">
              <template #default="{ row }">{{ formatQty(row.needQty) }} {{ units.labelOf(row.stockUnit) }}</template>
            </el-table-column>
          </el-table>
        </section>

        <el-tabs v-model="bottomTab">
          <el-tab-pane label="生成的采购单" name="refs">
            <DocRefs ref="refsRef" :load="loadRefs" :empty-text="can('toPurchase') ? '还没生成采购单：勾要买的行，点「生成采购单」' : '还没生成采购单'" />
          </el-tab-pane>
          <el-tab-pane label="操作记录" name="logs" lazy>
            <DocLogList ref="logRef" :load="loadLogs" :actions="MRP_LOG_ACTION" :statuses="LOG_STATUSES" />
          </el-tab-pane>
        </el-tabs>

        <BatchBar
          v-if="can('edit')"
          ref="batchRef"
          :rows="selected"
          :table="tableRef"
          unit="行"
          :row-name="(r: MrpItem) => r.skuCode"
          @done="onBatchDone"
        >
          <template #default="{ running }">
            <el-button size="small" :disabled="running || working" @click="openSetSupplier">设供应商</el-button>
          </template>
        </BatchBar>
      </div>

      <aside class="doc-aside">
        <section class="panel">
          <div class="panel-head">算料单信息</div>
          <div class="panel-body">
            <dl class="doc-props">
              <dt>制单</dt>
              <dd>{{ detail.createByName ?? '—' }} · {{ formatDate(detail.createTime) }}</dd>
              <dt>确认</dt>
              <dd>{{ detail.auditTime ? `${detail.auditByName ?? '—'} · ${formatDate(detail.auditTime)}` : '—' }}</dd>
              <template v-if="detail.closeTime">
                <dt>关闭</dt>
                <dd>{{ detail.closeByName ?? '自动' }} · {{ formatDate(detail.closeTime) }}</dd>
              </template>
              <dt>备注</dt>
              <dd>
                <el-input v-model="remark" size="small" type="textarea" :autosize="{ minRows: 1 }" maxlength="160" :disabled="detail.status === 'CLOSED' || !canEditSide" @change="saveRemark" />
              </dd>
            </dl>
          </div>
        </section>
        <section class="panel">
          <div class="panel-head">附件</div>
          <div class="panel-body">
            <DocAttachments :load="loadFiles" :save="saveFiles" :disabled="detail.status === 'CLOSED' || !canEditSide" @changed="logRef?.reload()" />
          </div>
        </section>
      </aside>
    </div>

    <el-dialog
      v-model="supplierDialogVisible"
      :title="`设供应商（${editableSelectedCount} 行）`"
      width="min(440px, 94vw)"
      append-to-body
      :before-close="supplierGuard.beforeClose"
    >
      <p class="dim dialog-desc">
        将所选 {{ editableSelectedCount }} 行的供应商统一修改为下列供应商。{{ skippedSupplierCount ? `另外 ${skippedSupplierCount} 行当前不能修改供应商，将跳过。` : '' }}
      </p>
      <el-form label-position="top">
        <el-form-item label="供应商" required>
          <SupplierSelect
            v-model="supplierForm.supplierId"
            v-model:label="supplierForm.supplierName"
            usage="BULK"
            :product-line="detail?.productLine"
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
.detail {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 280px;
  gap: 20px;
  align-items: start;
}

.body {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

@media (max-width: 1280px) {
  .detail {
    grid-template-columns: 1fr;
  }
}

.sub {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 14px;
  margin: 0;
  font-size: 13px;
}

.small {
  font-size: 11.5px;
}

.head-sub {
  margin-left: 8px;
  font-size: 12px;
  font-weight: 400;
}

.dialog-desc {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.6;
}

.warn-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
  font-size: 13px;
  color: var(--lm-pending-text);
  background: var(--lm-pending-bg);
  border: 1px solid var(--lm-pending-line);
  border-radius: var(--lm-radius);
}

.up {
  color: var(--lm-done-text);
}

.down,
.danger {
  color: var(--lm-danger-text);
}

.warn {
  color: var(--lm-pending-text);
}

.link-btn {
  padding: 0;
  font: inherit;
  color: var(--lm-accent);
  cursor: pointer;
  background: none;
  border: none;
}

.transit-edit {
  display: inline-flex;
  gap: 6px;
  align-items: center;
}

.transit-edit .el-input-number,
.suggest-input {
  width: 88px;
}

.link-btn.warn {
  color: var(--lm-pending-text);
}

.link-btn:disabled {
  color: inherit;
  cursor: default;
}

:deep(.bad-row) td {
  background: var(--lm-danger-bg) !important;
}

:deep(.expand-hidden .cell) {
  display: none;
}

/* 表格横着滚到右边再点展开，内容贴着看得见的左边，不留在最左端看不见（走查 T-693633） */
.expand {
  position: sticky;
  left: 0;
  display: flex;
  flex-wrap: wrap;
  gap: 24px;
  width: fit-content;
  padding: 6px 16px 10px 56px;
}

.expand h5 {
  margin: 0 0 6px;
  font-size: 12.5px;
  font-weight: 600;
}

.expand p {
  margin: 0;
  font-size: 12px;
}

.mini {
  font-size: 12px;
  border-collapse: collapse;
}

.mini th,
.mini td {
  padding: 4px 10px;
  text-align: left;
  border-bottom: 1px solid var(--lm-line-soft);
}

.mini th {
  font-weight: 500;
  color: var(--lm-muted);
}

.mini .num {
  text-align: right;
}

:global(.msg-link) {
  margin-left: 2px;
  color: var(--lm-accent);
}
</style>
