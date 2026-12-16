<script setup lang="ts">
import ThumbImage from '@/components/ThumbImage.vue'
import { routeId } from '@/utils/entityId'
import { computed, h, onActivated, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { orderApi as orderApiBase } from '@/api/order'
import BlankState from '@/components/BlankState.vue'
import DataPick, { type PickedRows } from '@/components/DataPick.vue'
import DictSelect from '@/components/DictSelect.vue'
import PageHeader from '@/components/PageHeader.vue'
import SkuMatrix from '@/components/SkuMatrix.vue'
import UserSelect from '@/components/UserSelect.vue'
import CompanySelect from '@/components/doc/CompanySelect.vue'
import DocAttachments from '@/components/doc/DocAttachments.vue'
import { addDaysStr, reloadOnConflict, showSilentError, todayStr } from '@/components/doc/docUtils'
import { useFileDrop } from '@/composables/useFileDrop'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { restoreDraftValue } from '@/utils/draft'
import { useTabsStore } from '@/stores/tabs'
import { useUserStore } from '@/stores/user'
import { companyApi } from '@/api/basic'
import { dictHas, useLastChoices } from '@/utils/lastChoices'
import type { OrderDetail, OrderForm, OrderItemForm, OrderStyleOption } from '@/types/order'
import { STYLE_STATUS, type StylePickRow } from '@/types/style'
import type { FileVO } from '@/types/system'
import { formatMoney, formatPrice, formatQty } from '@/utils/format'
import { ApiError, MAX_UPLOAD_SIZE } from '@/utils/request'
import {
  applySkuValues,
  buildSkuRows,
  formatExcelFillSummary,
  hasMixedPrices,
  hydrateSkuValues,
  lineAmountCents,
  MAX_UNIT_PRICE,
  syncUniformPrice,
  validateOrderCapacity,
  type SkuValues,
} from '@/utils/orderSku'
import { orNull } from '@/views/basic/common'
import { bindCompanyApi } from '@/utils/companyScope'
import { useFieldAccess } from '@/composables/useFieldAccess'
const { canSeeOrderPrice } = useFieldAccess()
const orderApi = bindCompanyApi(orderApiBase, () => savedCompanyId.value ?? head.companyId)

/**
 * 需求订单整页表单（/orders/new、/orders/:id/edit，docs/api/02 §1.2、§3.5、§4.2）。
 * - 单头两列；主体空着 = 后端用我的默认主体（登录信息里没有默认主体，前端选不上）
 * - 一个款一块，逐 SKU 保存单价/交期/备注。整款、尺码单价改了直接同步到各格（RFC 032 #6），各格单价本来就不同的不覆盖，
 *   点「应用」才统一；整款交期 / 备注照旧点「应用」才覆盖
 * - 新建页带 ?styleId= 先把这个款加进来（款式详情的"下订单"）；页签留着时再带别的款进来，加到后面
 * - 返单（RFC 016 §2，RFC 023 §19 把翻单、补单合成返单）：/orders/<原单 id>/repeat，照原单填单头和明细（单价照原单，看不到销售价的
 *   原单价本来就是空的）；不带合同号、交期、行交期、附件；停用的款、不能下的颜色（停用、新资料包没配料）、停用的 SKU 不带，
 *   顶上提示是哪几个。存的时候带 sourceOrderId。地址里就有原单，keep-alive 和本地草稿都按地址分，不会和别的新建串
 * - 存草稿 / 提交审核：新建成功后不管提交过没过，这张草稿已经有了——提交没过就转到它的编辑页再弹原因，
 *   不留在"新建"上（不然再点一次又建一张）。编辑页保存后记下新的 version，提交没过留在页上接着改
 * - 有款不能下（资料包没生效、草稿款，RFC 026 §2）：那一块标红处带「去资料包」「去款式」（新页签打开，这张表单留着）；
 *   点提交时先说哪几个款会被拦，给"存草稿"——提交了也是被后端拦下
 */
const route = useRoute()
const router = useRouter()
const tabs = useTabsStore()
const user = useUserStore()

const path = route.path
/** 返单（RFC 016 §2、RFC 023 §19）：/orders/<原单 id>/repeat，每张原单自己一个页签；订单类型带返单 */
type CopyType = 'REORDER'
const copyMatch = /^\/orders\/(\d+)\/repeat$/.exec(path)
const copySource: { from: string; type: CopyType } | null = copyMatch ? { from: copyMatch[1]!, type: 'REORDER' } : null
const id = !copySource && route.params.id ? routeId(route.params.id) : null
const editing = id !== null

interface StyleBlock {
  opt: OrderStyleOption
  unitPrice: number | null
  bySizePrice: boolean
  sizePrices: Record<string, number | null | undefined>
  lineDueDate: string | null
  remark: string
  /** 款式 SKU id → 件数 */
  qtys: Record<string, number>
  values: Record<string, SkuValues>
}

const loaded = ref(!editing && !copySource)
const notFound = ref(false)
const loadError = ref<string | null>(null)
const saving = ref(false)
const version = ref(0)
const savedCompanyId = ref<string>()
const orderNo = ref('')

const head = reactive({
  companyId: user.defaultCompanyId,
  customerId: null as string | null,
  customerOrderNo: null as string | null,
  orderType: 'FIRST',
  brand: null as string | null,
  contractNo: '',
  orderDate: todayStr(),
  requiredDate: addDaysStr(todayStr(), 60),
  salesId: user.info?.id ?? null,
  merchId: user.info?.id ?? null,
  currency: 'CNY',
  deliveryReq: '',
  remark: '',
})
/** 干净的新建沿用上次新建选的主体、类型、品牌、币种（RFC 025 §2）；返单不用 */
const last = useLastChoices('order')
const REMEMBERED = ['companyId', 'orderType', 'brand', 'currency'] as const
/** 编辑时商品专员、跟单员的名字（UserSelect 还没搜过，不知道 id 叫什么） */
const names = reactive({ sales: user.info?.nickname ?? null, merch: user.info?.nickname ?? null })

const files = ref<FileVO[]>([])
const blocks = ref<StyleBlock[]>([])
const stylePicking = ref(false)
const pickedStyleIds = computed(() => blocks.value.map((b) => b.opt.styleId))
/** 品类线（RFC 013 §2）：一张订单只能放一条线的款；挑过款以后，选款式只列这条线的 */
const orderLine = ref<string | null>(null)
const pickParams = computed(() => (blocks.value.length && orderLine.value ? { productLine: orderLine.value } : undefined))

// 款式信息（opt）不进快照：回到页签时重取能不能下（资料包刚生效），不算改了东西。草稿里也就只有 styleId，
// 恢复草稿时按 styleId 重取款式信息再把件数、单价填回去（restoreDraft）
const initialStyleId = !id && !copySource && typeof route.query.styleId === 'string' && /^\d+$/.test(route.query.styleId) ? route.query.styleId : null
const guard = useUnsavedChanges(
  () => ({
    head,
    files: files.value,
    blocks: blocks.value.map(({ opt, ...rest }) => ({ styleId: opt.styleId, ...rest })),
  }),
  undefined,
  {
    identity: () => (id ? `edit:${id}` : copySource ? `repeat:${copySource.from}` : `new:${initialStyleId ?? ''}`),
    restore: restoreDraft,
  },
)

async function restoreDraft(data: unknown) {
  const d = (data ?? {}) as { head?: unknown; files?: unknown; blocks?: unknown }
  restoreDraftValue(head, d.head)
  restoreDraftValue(files.value, d.files)
  const saved = (Array.isArray(d.blocks) ? d.blocks : []) as Array<{ styleId?: unknown }>
  const ids = saved.map((b) => b.styleId).filter((v): v is string => typeof v === 'string')
  const opts = ids.length ? await orderApi.styleOptions(ids) : []
  const byId = new Map(opts.map((o) => [o.styleId, o]))
  blocks.value = saved.flatMap(({ styleId, ...rest }) => {
    const opt = typeof styleId === 'string' ? byId.get(styleId) : undefined
    if (!opt) return []
    const block: StyleBlock = { opt, unitPrice: null, bySizePrice: false, sizePrices: {}, lineDueDate: null, remark: '', qtys: {}, values: {} }
    restoreDraftValue(block, rest)
    return [block]
  })
  if (blocks.value.length && !orderLine.value) orderLine.value = blocks.value[0].opt.productLine
}

const skuCells = (opt: OrderStyleOption) => opt.skus.map((s) => ({ id: s.id, colorId: s.colorId, sizeCode: s.sizeCode, status: s.status }))

function valuesOf(b: StyleBlock, skuId: string): SkuValues {
  // el-table 会拿一个空行（row.id 是 undefined）先渲染一次插槽：这时不能往表单里加一条，不然一打开编辑就算"有没保存的修改"
  if (!skuId) return { price: null, lineDueDate: null, remark: null }
  return b.values[skuId] ??= { price: null, lineDueDate: null, remark: null }
}
function mixedValues(b: StyleBlock): boolean {
  const rows = buildSkuRows(b.opt.skus.map((s) => s.id), b.qtys, b.values)
  return (['price', 'lineDueDate', 'remark'] as const).some((key) => new Set(rows.map((r) => r[key])).size > 1)
}
function applyPrice(b: StyleBlock, size?: string) {
  const ids = b.opt.skus.filter((s) => !size || s.sizeCode === size).map((s) => s.id)
  applySkuValues(b.values, ids, { price: size ? b.sizePrices[size] ?? null : b.unitPrice })
}
function onUnitPriceChange(b: StyleBlock, val: number | null | undefined) {
  const next = val ?? null
  b.unitPrice = next
  const ids = b.opt.skus.map((s) => s.id)
  syncUniformPrice(b.values, ids, next)
}
function onSizePriceChange(b: StyleBlock, size: string, val: number | null | undefined) {
  const next = val ?? null
  b.sizePrices[size] = next
  const ids = b.opt.skus.filter((s) => s.sizeCode === size).map((s) => s.id)
  syncUniformPrice(b.values, ids, next)
}
function hasBlockMixedPrices(b: StyleBlock): boolean {
  return hasMixedPrices(b.opt.skus.map((s) => s.id), b.values)
}
function clearBlockQtys(b: StyleBlock) {
  b.qtys = {}
}
function applyDetails(b: StyleBlock) {
  applySkuValues(b.values, b.opt.skus.map((s) => s.id), { lineDueDate: b.lineDueDate, remark: orNull(b.remark) })
}
function blockQty(b: StyleBlock): number {
  return Object.values(b.qtys).reduce((s, q) => s + (q > 0 ? q : 0), 0)
}

function blockAmount(b: StyleBlock): number {
  return b.opt.skus.reduce((sum, sk) => {
    const q = b.qtys[sk.id] ?? 0
    const fallbackPrice = b.bySizePrice ? b.sizePrices[sk.sizeCode] : b.unitPrice
    const p = b.values[sk.id]?.price ?? fallbackPrice
    return Number.isSafeInteger(q) && q > 0 && p != null && Number.isFinite(p) && p >= 0 && p <= MAX_UNIT_PRICE ? sum + Number(lineAmountCents(p, q)) / 100 : sum
  }, 0)
}

const totalQty = computed(() => blocks.value.reduce((s, b) => s + blockQty(b), 0))
const totalAmount = computed(() => blocks.value.reduce((s, b) => s + blockAmount(b), 0))

/** 单价格子的提示：这个款（按尺码填时是这个尺码）启用 SKU 的吊牌价，几个不一样写范围；SKU 都没填用款式的（RFC 023 §14） */
function pricePlaceholder(opt: OrderStyleOption, size?: string) {
  const prices = opt.skus.filter((k) => k.status === 1 && (!size || k.sizeCode === size) && k.tagPrice != null).map((k) => k.tagPrice!)
  if (!prices.length) return opt.tagPrice == null ? '' : `吊牌价 ${formatPrice(opt.tagPrice)}`
  const min = Math.min(...prices)
  const max = Math.max(...prices)
  return min === max ? `吊牌价 ${formatPrice(min)}` : `吊牌价 ${formatPrice(min)}–${formatPrice(max)}`
}

/** 打开"按尺码填单价"：每个码先带统一单价，关掉时不动统一单价 */
function onBySizeChange(b: StyleBlock, on: boolean) {
  if (!on) return
  for (const sz of b.opt.sizes) if (b.sizePrices[sz] == null) b.sizePrices[sz] = b.unitPrice
}

async function appendStyles(styleIds: string[], options?: { silent?: boolean }): Promise<Map<string, { code: string; reason: string }>> {
  const skipped = new Map<string, { code: string; reason: string }>()
  const fresh = [...new Set(styleIds)].filter((sid) => !blocks.value.some((b) => b.opt.styleId === sid))
  if (!fresh.length) return skipped
  const opts = await orderApi.styleOptions(fresh)
  const returned = new Set<string>()
  for (const opt of opts) {
    returned.add(opt.styleId)
    if (blocks.value.length && orderLine.value && opt.productLine && opt.productLine !== orderLine.value) {
      if (!options?.silent) ElMessage.warning(`${opt.code} 不在当前订单品类线，已跳过`)
      skipped.set(opt.styleId, { code: opt.code, reason: '不在当前订单品类线' })
      continue
    }
    if (!orderLine.value && opt.productLine) orderLine.value = opt.productLine
    blocks.value.push({ opt, unitPrice: null, bySizePrice: false, sizePrices: {}, lineDueDate: null, remark: '', qtys: {}, values: {} })
  }
  for (const sid of fresh) {
    if (!returned.has(sid)) skipped.set(sid, { code: sid, reason: '找不到这个款式或没有权限' })
  }
  return skipped
}

// ---------- Excel 填数（RFC 028 §1.4） ----------
const excelInputRef = ref<HTMLInputElement>()
const excelBusy = ref(false)
const excelReportVisible = ref(false)
const excelReport = ref({ title: '', message: '', items: [] as { where: string; message: string }[] })

async function exportSkuTemplate() {
  if (!blocks.value.length) return
  excelBusy.value = true
  try {
    await orderApi.skuTemplate(blocks.value.map((b) => b.opt.styleId))
  } finally {
    excelBusy.value = false
  }
}

function onExcelCommand(cmd: string) {
  if (cmd === 'template') void exportSkuTemplate()
  else if (cmd === 'fill') excelInputRef.value?.click()
}

async function onExcelFile(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (file) await fillFromExcel(file)
}

/** 拖到款式区 = 点「Excel › 从 Excel 填」；不传 accept，让 .xls 之类进来由 fillFromExcel 提示另存为 .xlsx */
const excelDrop = useFileDrop({
  disabled: () => excelBusy.value || !loaded.value,
  onFiles: (files) => {
    if (files.length > 1) ElMessage.warning(`一次只能从一个 Excel 填，只取 ${files[0]!.name}，其余的没用`)
    void fillFromExcel(files[0]!)
  },
})

async function fillFromExcel(file: File) {
  if (excelBusy.value) return
  if (!/\.xlsx$/i.test(file.name)) {
    ElMessage.warning(`${file.name} 不是 .xlsx 文件，请先在 Excel 里另存为 .xlsx`)
    return
  }
  if (file.size > MAX_UPLOAD_SIZE) {
    ElMessage.warning(`文件超过 ${MAX_UPLOAD_SIZE / 1024 / 1024}MB，请拆分后再试`)
    return
  }
  excelBusy.value = true
  try {
    const res = await orderApi.parseSkuTemplate(file)
    const rows = res.rows ?? []
    const mismatches: { where: string; message: string }[] = (res.errors ?? []).map((e) => ({
      where: e.row > 0 ? `第 ${e.row} 行` : '整张表',
      message: e.message,
    }))
    const existingIds = new Set(blocks.value.map((b) => b.opt.styleId))
    const skippedStyles = rows.length ? await appendStyles(rows.map((r) => r.styleId), { silent: true }) : new Map()
    const blockByStyle = new Map(blocks.value.map((b) => [b.opt.styleId, b]))

    const skippedCounts = new Map<string, number>()
    const filledSkus = new Set<string>()
    const touchedBlocks = new Set<StyleBlock>()

    for (const row of rows) {
      if (skippedStyles.has(row.styleId)) {
        skippedCounts.set(row.styleId, (skippedCounts.get(row.styleId) ?? 0) + 1)
        continue
      }
      const block = blockByStyle.get(row.styleId)
      if (!block) {
        mismatches.push({ where: row.styleId, message: '款式未能加入当前订单' })
        continue
      }
      const sku = block.opt.skus.find((s) => s.id === row.styleSkuId)
      if (!sku) {
        mismatches.push({ where: block.opt.code, message: `SKU ${row.styleSkuId} 不在这个款里` })
        continue
      }
      const color = block.opt.colors.find((c) => c.id === sku.colorId)
      if (color && color.orderable === false) {
        mismatches.push({ where: sku.code, message: color.reason ?? '这个颜色不能下' })
        continue
      }
      if (sku.status === 0) {
        mismatches.push({ where: sku.code, message: '这个 SKU 已停用' })
        continue
      }
      block.qtys[sku.id] = row.qty
      const val = valuesOf(block, sku.id)
      if (canSeeOrderPrice.value && row.price != null) val.price = row.price
      if (row.lineDueDate != null && row.lineDueDate !== '') val.lineDueDate = row.lineDueDate
      filledSkus.add(sku.id)
      touchedBlocks.add(block)
    }

    for (const [sid, count] of skippedCounts) {
      const info = skippedStyles.get(sid)!
      mismatches.push({ where: info.code, message: count > 1 ? `${info.reason}（跳过 ${count} 个 SKU）` : info.reason })
    }

    // 新加入但一行都没填进去的款撤回，不留空块
    blocks.value = blocks.value.filter((b) => existingIds.has(b.opt.styleId) || touchedBlocks.has(b))
    if (!blocks.value.length) orderLine.value = null

    // 新加入与已有款：所有已填 SKU 的单价 / 行交期一致且有值时带到顶部；不一致不清顶部
    // （没单独填单价的格子靠顶部单价兜底，清了就丢价）
    let addedStyleCount = 0
    let updatedStyleCount = 0
    for (const b of touchedBlocks) {
      if (existingIds.has(b.opt.styleId)) updatedStyleCount++
      else addedStyleCount++
      const activeIds = Object.entries(b.qtys).filter(([, q]) => q > 0).map(([k]) => k)
      if (!activeIds.length) continue
      if (canSeeOrderPrice.value) {
        const prices = new Set(activeIds.map((k) => b.values[k]?.price ?? null))
        const only = prices.size === 1 ? [...prices][0] : null
        if (only != null) b.unitPrice = only
      }
      const dates = new Set(activeIds.map((k) => b.values[k]?.lineDueDate ?? null))
      const onlyDate = dates.size === 1 ? [...dates][0] : null
      if (onlyDate != null) b.lineDueDate = onlyDate
    }

    const n = filledSkus.size
    const summaryText = formatExcelFillSummary(n, addedStyleCount, updatedStyleCount)
    if (mismatches.length > 0) {
      excelReport.value = {
        title: n > 0 ? `从 Excel 填：有 ${mismatches.length} 处对不上` : '从 Excel 填没有对上的行',
        message: `${n > 0 ? `${summaryText}；` : ''}下面 ${mismatches.length} 处对不上，已跳过。`,
        items: mismatches,
      }
      excelReportVisible.value = true
    } else if (n > 0) {
      ElMessage.success(summaryText)
    } else {
      ElMessage.info('文件里没有填数量的行')
    }
  } finally {
    excelBusy.value = false
  }
}

function removeBlock(index: number) {
  blocks.value.splice(index, 1)
  if (!blocks.value.length) orderLine.value = null
}

async function refreshStyleOpts() {
  const ids = blocks.value.map((b) => b.opt.styleId)
  if (!ids.length) return
  try {
    const opts = await orderApi.styleOptions(ids)
    const map = new Map(opts.map((o) => [o.styleId, o]))
    for (const b of blocks.value) {
      const latest = map.get(b.opt.styleId)
      if (latest) b.opt = latest
    }
  } catch {
    // 刷新失败时不打断编辑，提交时后端会做最终校验
  }
}

function onPickedStyles(rows: PickedRows) {
  const picked = rows as StylePickRow[]
  if (new Set(picked.map((r) => r.productLine)).size > 1) {
    ElMessage.warning('一张订单只能放一条品类线的款，这次挑的里有几条线的：分开下单')
    return
  }
  if (!blocks.value.length || !orderLine.value) orderLine.value = picked[0]?.productLine ?? null
  void appendStyles(picked.map((r) => r.id))
}

const queryStyleId = (value: unknown) => (typeof value === 'string' && /^\d+$/.test(value) ? value : null)

// ---------- 返单（RFC 016 §2、RFC 023 §19） ----------
const COPY_LABEL: Record<CopyType, string> = { REORDER: '返单' }
/** 原单加载好了才有：存的时候带它的 id */
const copyFrom = ref<{ id: string; no: string; type: CopyType } | null>(null)

/**
 * 订单详情 → 一个款一块。copy 时不带：停用的款、不能下的颜色（矩阵里那一行只读，带过来就清不掉）、停用的 SKU、行交期；
 * 返回没带过来的（款号、"款号 颜色（原因）"、SKU 编码）
 */
async function blocksOf(d: OrderDetail, copy: boolean): Promise<{ blocks: StyleBlock[]; skipped: string[] }> {
  const opts = d.styles.length ? await orderApi.styleOptions(d.styles.map((s) => s.styleId)) : []
  const optMap = new Map(opts.map((o) => [o.styleId, o]))
  const skipped: string[] = []
  const blocks = d.styles.flatMap((st) => {
    const opt = optMap.get(st.styleId)
    if (!opt) throw new Error(`款式 ${st.styleCode} 的矩阵信息加载不全，请重试；原明细不会被删除`)
    if (copy && opt.status !== 'ENABLED') {
      skipped.push(`${st.styleCode}（${STYLE_STATUS[opt.status].label}）`)
      return []
    }
    let items = d.items.filter((i) => i.styleId === st.styleId)
    if (items.some((item) => !opt.skus.some((sku) => sku.id === item.styleSkuId))) {
      throw new Error(`款式 ${st.styleCode} 的部分历史 SKU 无法加载，请重试；原明细不会被删除`)
    }
    if (copy) {
      const skuOf = (i: (typeof items)[number]) => opt.skus.find((sku) => sku.id === i.styleSkuId)
      const colorOf = (i: (typeof items)[number]) => opt.colors.find((c) => c.id === skuOf(i)?.colorId)
      const blockedColors = new Set(items.map(colorOf).filter((c) => c && !c.orderable))
      blockedColors.forEach((c) => skipped.push(`${st.styleCode} ${c!.name}（${c!.reason ?? '不能下'}）`))
      const offSkus = items.filter((i) => !blockedColors.has(colorOf(i)) && skuOf(i)?.status !== 1)
      skipped.push(...offSkus.map((i) => i.skuCode))
      items = items.filter((i) => !blockedColors.has(colorOf(i)) && !offSkus.includes(i)).map((i) => ({ ...i, lineDueDate: null }))
      if (!items.length) return []
    }
    const qtys: Record<string, number> = {}
    const sizePrices: Record<string, number | null | undefined> = {}
    for (const it of items) {
      qtys[it.styleSkuId] = it.qty
      sizePrices[it.sizeCode] = it.price
    }
    const prices = new Set(items.map((i) => i.price))
    const dates = new Set(items.map((i) => i.lineDueDate))
    const remarks = new Set(items.map((i) => i.remark))
    return [{ opt, unitPrice: prices.size === 1 ? items[0]?.price ?? null : null, bySizePrice: false, sizePrices,
      lineDueDate: dates.size === 1 ? items[0]?.lineDueDate ?? null : null,
      remark: remarks.size === 1 ? items[0]?.remark ?? '' : '', qtys, values: hydrateSkuValues(items) }]
  })
  return { blocks, skipped }
}

/** 照原单填（原单可能是别的主体：取原单不带页面主体）。都取到了再一起写，取不到的时候表单不动 */
async function fillCopy(copy: { from: string; type: CopyType }) {
  const d = await orderApiBase.get(copy.from)
  const { blocks: filled, skipped } = await blocksOf(d, true)
  Object.assign(head, {
    companyId: d.companyId,
    customerId: d.customerId,
    customerOrderNo: null,
    orderType: copy.type,
    brand: d.brand,
    contractNo: '',
    orderDate: todayStr(),
    requiredDate: '',
    salesId: d.salesId,
    merchId: d.merchId,
    currency: d.currency,
    deliveryReq: d.deliveryReq ?? '',
    remark: d.remark ?? '',
  })
  names.sales = d.salesName
  names.merch = d.merchName
  files.value = []
  orderLine.value = d.productLine
  blocks.value = filled
  copyFrom.value = { id: d.id, no: d.no, type: copy.type }
  tabs.rename(path, `${COPY_LABEL[copy.type]} ${d.no}`)
  if (skipped.length) ElMessage.warning(`停用了、没带过来：${skipped.join('、')}`)
}

async function init() {
  loadError.value = null
  notFound.value = false
  loaded.value = false
  if (id === null) {
    const copy = copySource
    try {
      if (copy) {
        await fillCopy(copy)
      } else {
        await last.restore(head, {
          companyId: async (v) => (await companyApi.options()).some((c) => c.id === v),
          orderType: dictHas('order_type'), brand: dictHas('brand'), currency: dictHas('currency'),
        })
        const sid = queryStyleId(route.query.styleId)
        if (sid) await appendStyles([sid])
      }
      loaded.value = true
      guard.markSaved()
    } catch (e) {
      if (copy && e instanceof ApiError && e.code === 404) notFound.value = true
      else loadError.value = e instanceof Error ? e.message : copy ? '原单加载失败，请重试' : '款式加载失败，请重试'
    }
    return
  }
  try {
    const d = await orderApi.get(id)
    savedCompanyId.value = d.companyId
    version.value = d.version
    orderNo.value = d.no
    orderLine.value = d.productLine
    Object.assign(head, {
      companyId: d.companyId,
      customerId: d.customerId,
      customerOrderNo: d.customerOrderNo,
      orderType: d.orderType,
      brand: d.brand,
      contractNo: d.contractNo ?? '',
      orderDate: d.orderDate,
      requiredDate: d.requiredDate,
      salesId: d.salesId,
      merchId: d.merchId,
      currency: d.currency,
      deliveryReq: d.deliveryReq ?? '',
      remark: d.remark ?? '',
    })
    names.sales = d.salesName
    names.merch = d.merchName
    blocks.value = (await blocksOf(d, false)).blocks
    tabs.rename(path, `编辑 ${d.no}`)
    loaded.value = true
    guard.markSaved()
  } catch (e) {
    if (e instanceof ApiError && e.code === 404) notFound.value = true
    else loadError.value = e instanceof Error ? e.message : '订单加载失败，请重试'
  }
}

onMounted(init)

let activated = false
onActivated(() => {
  if (!activated) {
    activated = true
    return
  }
  if (!notFound.value && blocks.value.some((b) => b.opt.problem)) {
    void refreshStyleOpts()
  }
})

// 新建页签留着、款式详情又点"下订单"带了别的款进来：加到后面
watch(
  () => route.query.styleId,
  (value) => {
    if (route.path !== path || editing || copySource) return
    const sid = queryStyleId(value)
    if (sid) void appendStyles([sid])
  },
)

/**
 * 款上填了单价、行交期、行备注却没点"应用"的：保存时补进还空着的格子（格子里单独填过的不动）。
 * 不补的话填了也静默丢掉，下成 0 元单（走查 T-8a56c5）
 */
function filledValues(b: StyleBlock): Record<string, SkuValues> {
  const out: Record<string, SkuValues> = {}
  for (const s of b.opt.skus) {
    const v = { ...valuesOf(b, s.id) }
    const batchPrice = b.bySizePrice ? b.sizePrices[s.sizeCode] ?? null : b.unitPrice
    if (v.price == null && batchPrice != null) v.price = batchPrice
    if (v.lineDueDate == null && b.lineDueDate) v.lineDueDate = b.lineDueDate
    if (v.remark == null && orNull(b.remark)) v.remark = orNull(b.remark)
    out[s.id] = v
  }
  return out
}

function buildItems(): OrderItemForm[] {
  return blocks.value.flatMap((b) => buildSkuRows(b.opt.skus.map((s) => s.id), b.qtys, filledValues(b)))
}

function buildForm(): OrderForm | null {
  if (!head.companyId || !head.orderType || !head.orderDate || !head.requiredDate || !head.salesId || !head.merchId || !head.currency) {
    ElMessage.warning('主体、订单类型、下单日期、要求交期、商品专员、跟单员、币种要填')
    return null
  }
  const items = buildItems()
  if (!items.length) {
    ElMessage.warning('至少填一格件数')
    return null
  }
  const capacityError = validateOrderCapacity(items)
  if (capacityError) { ElMessage.warning(capacityError); return null }
  return {
    companyId: head.companyId,
    orderType: head.orderType,
    customerId: head.customerId,
    customerOrderNo: head.customerOrderNo,
    contractNo: orNull(head.contractNo),
    brand: head.brand,
    orderDate: head.orderDate,
    requiredDate: head.requiredDate,
    salesId: head.salesId,
    merchId: head.merchId,
    currency: head.currency,
    deliveryReq: orNull(head.deliveryReq),
    remark: orNull(head.remark),
    items,
  }
}

/** 提交审核：静默请求，资料包检查没过（1000 + 清单）弹表格。返回提交上了没有 */
async function submit(orderId: string, ver: number): Promise<boolean> {
  try {
    await orderApi.act(orderId, 'submit', { version: ver }, { silent: true })
    return true
  } catch (e) {
    if (!(e instanceof ApiError)) throw e
    showSilentError(e)
    return false
  }
}

/** 款不能下的地方去哪改：启用的款缺资料包去资料包页签，草稿款去款式；停用的没处去 */
function problemLink(opt: OrderStyleOption) {
  if (opt.status === 'ENABLED') return { to: `/styles/${opt.styleId}?tab=techpack`, label: '去资料包' }
  if (opt.status === 'DRAFT') return { to: `/styles/${opt.styleId}`, label: '去款式' }
  return null
}

/** 提交前：有款不能下就先说，给"存草稿"（提交了也是被拦）。返回 null = 不存了 */
async function checkBeforeSubmit(): Promise<boolean | null> {
  if (blocks.value.some((b) => b.opt.problem)) await refreshStyleOpts()
  const bad = blocks.value.filter((b) => b.opt.problem)
  if (!bad.length) return true
  try {
    await ElMessageBox.confirm(
      h('div', [...bad.map((b) => h('p', `${b.opt.code}：${b.opt.problem}`)), h('p', { class: 'dim' }, '可以先存成草稿，改好以后再提交。')]),
      `${bad.length} 个款现在不能下，提交会被拦`,
      { confirmButtonText: '存草稿', cancelButtonText: '先不存', distinguishCancelAndClose: true },
    )
    return false
  } catch {
    return null
  }
}

async function save(andSubmit: boolean) {
  if (!(await guard.waitForUploads())) return
  if (andSubmit) {
    const ok = await checkBeforeSubmit()
    if (ok === null) return
    andSubmit = ok
  }
  const form = buildForm()
  if (!form) return
  saving.value = true
  try {
    if (id !== null) {
      version.value = await orderApi.update(id, { ...form, version: version.value, expectedCompanyId: savedCompanyId.value })
      savedCompanyId.value = form.companyId
      guard.markSaved()
      if (andSubmit && !(await submit(id, version.value))) return
      ElMessage.success(andSubmit ? `${orderNo.value} 提交审核了` : `${orderNo.value} 已保存`)
      await leave(`/orders/${id}`)
      return
    }
    const saved = await orderApi.create({ ...form, files: files.value, sourceOrderId: copyFrom.value?.id ?? null })
    if (!copySource) last.save(head, [...REMEMBERED])
    guard.markSaved()
    if (andSubmit && !(await submit(saved.id, saved.version))) {
      // 草稿已经建好了：去它的编辑页接着改（原因已经弹出来了），新建页签关掉
      await leave(`/orders/${saved.id}/edit`)
      return
    }
    ElMessage.success(andSubmit ? '订单建好了，已提交审核' : '订单草稿存好了')
    await leave(`/orders/${saved.id}`)
  } catch (e) {
    if (!reloadOnConflict(e, init) && !(e instanceof ApiError)) throw e
  } finally {
    saving.value = false
  }
}

/** 去别的页，关掉这个表单页签（取消是明确不要了，不再问） */
async function leave(to: string) {
  guard.discardUploads()
  guard.markSaved()
  await router.push(to)
  tabs.close(path, to)
}

const backTo = editing ? `/orders/${id}` : copySource ? `/orders/${copySource.from}` : '/orders'
</script>

<template>
  <div>
    <PageHeader
      :title="editing ? `编辑 ${orderNo}` : copyFrom ? `${COPY_LABEL[copyFrom.type]}：从 ${copyFrom.no}` : '新建需求订单'"
      :sub="copyFrom ? '改好数量和交期再保存；审核时锁定当时生效的资料包，不沿用原单的版本' : undefined"
      :back="{ label: editing ? orderNo || '需求订单' : copySource ? copyFrom?.no ?? '原单' : '需求订单', to: backTo }">
      <template #actions>
        <el-button @click="leave(backTo)">取消</el-button>
        <el-button :loading="saving" :disabled="!loaded" @click="save(false)">{{ editing ? '保存' : '存草稿' }}</el-button>
        <el-button v-perm="'order:order:submit'" type="primary" :loading="saving" :disabled="!loaded" @click="save(true)">
          {{ editing ? '保存并提交' : '提交审核' }}
        </el-button>
      </template>
    </PageHeader>

    <BlankState v-if="notFound" title="这张订单不存在，可能已经删了">
      <el-button @click="leave('/orders')">回订单列表</el-button>
    </BlankState>

    <el-alert v-else-if="loadError" :title="loadError" type="error" :closable="false"><el-button @click="init">重试</el-button></el-alert>
    <div v-else v-loading="!loaded" class="page">
      <el-form label-position="top" class="form-grid order-head">
        <el-form-item label="主体" required>
          <CompanySelect v-model="head.companyId" placeholder="选主体" />
        </el-form-item>
        <el-form-item label="订单类型" required>
          <DictSelect v-model="head.orderType" type="order_type" />
        </el-form-item>
        <el-form-item label="品牌">
          <DictSelect v-model="head.brand" type="brand" clearable />
        </el-form-item>
        <el-form-item label="合同号">
          <el-input v-model="head.contractNo" maxlength="60" />
        </el-form-item>
        <el-form-item label="下单日期" required>
          <el-date-picker v-model="head.orderDate" type="date" value-format="YYYY-MM-DD" :clearable="false" />
        </el-form-item>
        <el-form-item label="要求交期" required>
          <el-date-picker v-model="head.requiredDate" type="date" value-format="YYYY-MM-DD" :clearable="false" />
        </el-form-item>
        <el-form-item label="商品专员" required>
          <UserSelect v-model="head.salesId" :label="names.sales" />
        </el-form-item>
        <el-form-item label="跟单员" required>
          <UserSelect v-model="head.merchId" :label="names.merch" />
        </el-form-item>
        <el-form-item label="币种" required>
          <DictSelect v-model="head.currency" type="currency" />
        </el-form-item>
        <el-form-item label="送货要求">
          <el-input v-model="head.deliveryReq" maxlength="200" placeholder="如：分色分码装箱" />
        </el-form-item>
        <el-form-item label="备注" class="full">
          <el-input v-model="head.remark" maxlength="200" />
        </el-form-item>
      </el-form>

      <div class="styles-zone" :class="{ dragging: excelDrop.dragging.value }" v-on="excelDrop.listeners">
        <div class="sec-bar">
          <h3 class="sec">款式</h3>
          <span class="summary num">合计 <strong>{{ formatQty(totalQty) }}</strong> 件<template v-if="canSeeOrderPrice"> · {{ head.currency }} <strong>{{ formatMoney(totalAmount) }}</strong></template></span>
          <el-dropdown trigger="click" @command="onExcelCommand">
            <el-button :loading="excelBusy">Excel<el-icon class="el-icon--right"><ArrowDown /></el-icon></el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="template" :disabled="!blocks.length || excelBusy" :title="blocks.length ? undefined : '先加款式，再导出模板'">
                  导出模板
                </el-dropdown-item>
                <el-dropdown-item command="fill" :disabled="excelBusy">从 Excel 填</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <el-button icon="Plus" @click="stylePicking = true">加款式</el-button>
          <input ref="excelInputRef" type="file" accept=".xlsx" class="sr-only" @change="onExcelFile" />
        </div>

        <p v-if="!blocks.length" class="empty dim">还没加款式：点「加款式」从款式库挑，一个款一张矩阵</p>

        <section v-for="(b, bIdx) in blocks" :key="b.opt.styleId" class="panel style-block">
          <div class="panel-head block-head">
            <span class="st-info">
              <ThumbImage v-if="b.opt.image" :src="b.opt.image.thumbUrl" alt="" class="thumb" />
              <span class="code">{{ b.opt.code }}</span>
              <strong>{{ b.opt.name }}</strong>
              <span v-if="b.opt.problem" class="problem">{{ b.opt.problem }}<router-link v-if="problemLink(b.opt)" :to="problemLink(b.opt)!.to" class="problem-link">{{ problemLink(b.opt)!.label }}</router-link></span>
              <span v-else-if="b.opt.currentPackVersion != null" class="dim">资料包 V{{ b.opt.currentPackVersion }}</span>
            </span>
            <span class="st-acts num">
              {{ formatQty(blockQty(b)) }} 件<template v-if="canSeeOrderPrice"> · {{ formatMoney(blockAmount(b)) }}</template>
              <el-button v-if="blockQty(b) > 0" link @click="clearBlockQtys(b)">清空件数</el-button>
              <el-button link type="danger" @click="removeBlock(bIdx)">去掉这个款</el-button>
            </span>
          </div>
          <div class="panel-body">
            <div class="line-controls">
              <label v-if="canSeeOrderPrice" class="ctrl">
                <span class="dim">单价</span>
                <el-input-number
                  :model-value="b.unitPrice"
                  data-testid="order-batch-price"
                  :max="MAX_UNIT_PRICE"
                  size="small"
                  :min="0"
                  :precision="4"
                  :controls="false"
                  :value-on-clear="null"
                  :disabled="b.bySizePrice"
                  :placeholder="pricePlaceholder(b.opt)"
                  @update:model-value="onUnitPriceChange(b, $event)"
                />
              </label>
              <el-button v-if="canSeeOrderPrice" data-testid="order-apply-price" size="small" :disabled="b.bySizePrice" @click="applyPrice(b)">应用整款单价</el-button>
              <el-checkbox v-if="canSeeOrderPrice" v-model="b.bySizePrice" @change="onBySizeChange(b, Boolean($event))">按尺码填单价</el-checkbox>
              <label class="ctrl">
                <span class="dim">行交期</span>
                <el-date-picker v-model="b.lineDueDate" size="small" type="date" value-format="YYYY-MM-DD" placeholder="同要求交期" />
              </label>
              <label class="ctrl grow">
                <span class="dim">行备注</span>
                <el-input v-model="b.remark" size="small" maxlength="120" />
              </label>
              <el-button size="small" @click="applyDetails(b)">应用整款交期 / 备注</el-button>
            </div>
            <p v-if="mixedValues(b)" class="dim">
              {{ hasBlockMixedPrices(b) ? '各格单价不同：修改顶部单价不会自动覆盖，点「应用整款单价」才统一覆盖。' : '多个值：各 SKU 的明细分别保留；修改整款交期 / 备注后点「应用」才覆盖。' }}
            </p>
            <SkuMatrix v-model="b.qtys" :sizes="b.opt.sizes" :colors="b.opt.colors" :skus="skuCells(b.opt)" size-extra-label="单价">
              <template v-if="canSeeOrderPrice && b.bySizePrice" #size-extra="{ size: sz }">
                <div class="size-price">
                  <el-input-number :data-testid="`order-size-price-${sz}`" :max="MAX_UNIT_PRICE" :model-value="b.sizePrices[sz]" size="small" :min="0" :precision="4" :controls="false" :value-on-clear="null" :placeholder="pricePlaceholder(b.opt, sz)" @update:model-value="onSizePriceChange(b, sz, $event)" />
                  <el-button :data-testid="`order-apply-size-price-${sz}`" size="small" link @click="applyPrice(b, sz)">应用本尺码</el-button>
                </div>
              </template>
            </SkuMatrix>
            <el-collapse class="sku-values">
              <el-collapse-item :title="canSeeOrderPrice ? '逐 SKU 单价 / 行交期 / 备注' : '逐 SKU 行交期 / 备注'" name="sku-values">
                <el-table :data="b.opt.skus.filter((sk) => (b.qtys[sk.id] ?? 0) > 0)" size="small" max-height="360">
                  <el-table-column label="SKU" min-width="170"><template #default="{ row }">{{ row.code }} · {{ row.sizeCode }}</template></el-table-column>
                  <el-table-column v-if="canSeeOrderPrice" label="单价" width="150" class-name="num" align="right"><template #default="{ row }"><el-input-number v-model="valuesOf(b, row.id).price" :min="0" :max="MAX_UNIT_PRICE" :precision="4" :controls="false" size="small" /></template></el-table-column>
                  <el-table-column label="行交期" width="175"><template #default="{ row }"><el-date-picker v-model="valuesOf(b, row.id).lineDueDate" type="date" value-format="YYYY-MM-DD" placeholder="同要求交期" size="small" /></template></el-table-column>
                  <el-table-column label="备注" width="180"><template #default="{ row }"><el-input v-model="valuesOf(b, row.id).remark" maxlength="120" size="small" /></template></el-table-column>
                </el-table>
              </el-collapse-item>
            </el-collapse>
          </div>
        </section>
        <div v-if="excelDrop.dragging.value" class="drop-mask"><span class="drop-label">松开就从 Excel 填数</span></div>
      </div>

      <template v-if="!editing">
        <h3 class="sec files-h">附件</h3>
        <DocAttachments v-model="files" />
      </template>
    </div>

    <DataPick v-model="stylePicking" kind="style" :have="pickedStyleIds" :params="pickParams" @pick="onPickedStyles" />

    <el-dialog v-model="excelReportVisible" :title="excelReport.title" width="min(560px, 94vw)" append-to-body>
      <p class="excel-report-msg">{{ excelReport.message }}</p>
      <el-table :data="excelReport.items" max-height="360">
        <el-table-column prop="where" label="位置" width="110" class-name="code" />
        <el-table-column prop="message" label="原因" min-width="260" />
      </el-table>
      <template #footer>
        <el-button type="primary" @click="excelReportVisible = false">知道了</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.order-head {
  max-width: 860px;
}

.order-head :deep(.el-select),
.order-head :deep(.el-date-editor) {
  width: 100%;
}

.styles-zone {
  position: relative;
}

.drop-label {
  position: sticky;
  top: 80px;
  bottom: 24px;
}

.sec-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  padding-top: 14px;
  margin: 8px 0 12px;
  border-top: 1px solid var(--lm-line-soft);
}

.sec {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
}

.files-h {
  margin: 18px 0 10px;
}

.summary {
  flex: 1;
  font-size: 13px;
}

.empty {
  padding: 28px 0;
  text-align: center;
}

.style-block {
  margin-bottom: 14px;
}

.block-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.st-info,
.st-acts {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.st-acts {
  font-size: 12.5px;
  font-weight: 400;
}

.thumb {
  width: 30px;
  height: 30px;
  object-fit: cover;
  border: 1px solid var(--lm-line-soft);
  border-radius: 4px;
}

.problem {
  font-size: 12px;
  font-weight: 400;
  color: var(--lm-danger-text);
}

.problem-link {
  margin-left: 8px;
  color: var(--lm-accent);
}

.line-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 14px;
  margin-bottom: 12px;
  font-size: 12.5px;
}

.ctrl {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.ctrl.grow {
  flex: 1;
  min-width: 200px;
}

/* 输入框挤的时候标签不折成两行（"行备 / 注"） */
.ctrl > .dim {
  flex-shrink: 0;
  white-space: nowrap;
}

.size-price :deep(.el-input-number) {
  width: 76px;
}

.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

.excel-report-msg {
  margin: 0 0 12px;
  color: var(--lm-danger-text);
}
</style>
