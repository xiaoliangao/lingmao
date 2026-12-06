import type { ColorOption, MaterialGroupPickSku } from '@/types/basic'
import type { BomItem, BomSku, BomSkuMode, CostMode, TechPackBrief } from '@/types/techpack'
import { colorSizeKey, formatSpecSwapSummary, planSpecSwap, type SpecSwapPlan } from './bomSizeSku.ts'

/**
 * 物料清单表格改版（RFC 030）纯业务逻辑：
 * - 尺码段压缩（sizeRunsText）
 * - 规格列分段与刻度数据（specSegments）
 * - 单行与整单预估成本计算（和后端 CostCalculator / Num 完全一致的精确十进制 HALF_UP 到分）
 * - 行内数字校验与向下填充规划（validateInlineNumber / planFillDown）
 * - 从别的款复制时按颜色、尺码对齐（copyRowsFromPack / pickDefaultCopyPackId / pushRecentStyle）
 * - 固定/随款色按尺码拆分与按码换规格（splitSkusBySize / splitColorSkusBySize / applySpecSwapToRow）
 *
 * 保持纯 TypeScript、不依赖 Vue / Element Plus，node --test 直接运行。
 */

/** 进核价"面料"块的物料类型，和后端 CostCalculator.FABRIC_TYPES 一致 */
export const FABRIC_MATERIAL_TYPES: ReadonlySet<string> = new Set(['FABRIC', 'LINING'])

export type BomInlineField = 'usage' | 'loss' | 'price' | 'remark'


/**
 * 深拷贝页面上的行数据。不用 structuredClone：页面上的行是 Vue 的响应式代理，structuredClone 拷不了代理，
 * 会抛 DataCloneError（12-05 换规格时整个资料包页签白掉）。这里的数据都是接口来的 JSON（字符串、数字、null、图片对象），按 JSON 拷就够
 */
export function cloneData<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T
}

// ---------- 1. 尺码段压缩 ----------

export interface SizeRunsResult {
  /** 显示文案，超过 maxRuns 截断为"前两截…等 N 个码" */
  text: string
  /** 不截断的完整文案（tooltip 用） */
  full: string
  /** 选中的有效尺码个数 */
  count: number
  /** 是否发生了截断 */
  truncated: boolean
}

/**
 * 按 sizes 的顺序把选中的尺码压成连续段：
 * - 3 个及以上连续码写成 "首–尾"
 * - 2 个连续码写成 "a、b"
 * - 1 个码写成 "a"
 * 断开超过 maxRuns（默认 2）截时，text 写前 maxRuns 截 + "…等 N 个码"，full 保留全部截。
 */
export function sizeRunsText(
  sizes: readonly string[],
  picked: readonly string[],
  options?: { maxRuns?: number },
): SizeRunsResult {
  const maxRuns = options?.maxRuns ?? 2
  const pickedSet = new Set(picked)
  const runs: string[][] = []
  let current: string[] = []
  let count = 0

  for (const sz of sizes) {
    if (pickedSet.has(sz)) {
      current.push(sz)
      count++
    } else if (current.length) {
      runs.push(current)
      current = []
    }
  }
  if (current.length) runs.push(current)

  if (!count) {
    return { text: '', full: '', count: 0, truncated: false }
  }

  const formatted = runs.map((run) => (run.length >= 3 ? `${run[0]}–${run[run.length - 1]}` : run.join('、')))
  const full = formatted.join('、')
  if (formatted.length > maxRuns) {
    return {
      text: `${formatted.slice(0, maxRuns).join('、')}…等 ${count} 个码`,
      full,
      count,
      truncated: true,
    }
  }
  return { text: full, full, count, truncated: false }
}

// ---------- 2. 规格分段与刻度 ----------

export type SpecSegmentKind = 'spec' | 'mixed' | 'missing' | 'none'

export interface SpecSegment {
  kind: SpecSegmentKind
  /** 规格文本 / "各色不同" / "没配" / "—" */
  label: string
  sizes: string[]
  runsText: string
  runsFull: string
  truncated: boolean
  /** 正常规格段从 0 递增的配色序号；特殊段为 -1 */
  toneIndex: number
}

export interface SpecRulerTick {
  sizeCode: string
  kind: SpecSegmentKind
  label: string
  /** 悬停提示，如 "170/74A：40*30" */
  title: string
  toneIndex: number
}

export interface SpecDisplay {
  /** simple：固定/随款色，或随尺码但只有一段（不画刻度）；segmented：多段（画分段 + 刻度） */
  mode: 'simple' | 'segmented'
  /** simple 模式下的显示文字 */
  text: string
  /** simple 模式下的类型 */
  kind: SpecSegmentKind
  /** 随尺码 / 随款色和尺码时的分段结果 */
  segments: SpecSegment[]
  /** 随尺码 / 随款色和尺码时每码一格的刻度 */
  ticks: SpecRulerTick[]
}

function normSpec(spec: string | null | undefined): string {
  return (spec ?? '').trim()
}

function simpleSpecOfSkus(skus: readonly BomSku[]): { text: string; kind: SpecSegmentKind } {
  const seen = new Set<string>()
  const specs: string[] = []
  for (const sk of skus) {
    const sp = normSpec(sk.skuSpec)
    if (sp && !seen.has(sp)) {
      seen.add(sp)
      specs.push(sp)
    }
  }
  if (!specs.length) return { text: '—', kind: 'none' }
  return { text: specs.join(' / '), kind: 'spec' }
}

/**
 * 计算一行 BOM 的规格列显示内容与刻度数据（RFC 030 §2）：
 * - FIXED / BY_COLOR：去重后的规格用 " / " 拼起来；无规格为 "—"
 * - BY_SIZE / BY_COLOR_SIZE：按每个尺码的规格分段；BY_COLOR_SIZE 某码各色规格不同为"各色不同"段；没配任何 SKU 的码为"没配"段；
 *   只有一段时退回 simple 模式（只写规格，不画刻度）
 */
export function specSegments(
  row: Pick<BomItem, 'skuMode' | 'skus'>,
  sizes: readonly string[],
  options?: { maxChars?: number },
): SpecDisplay {
  // 规格列窄：码的文字放得下（裤子 28、30 这种）就全写；号型码断成几截放不下时只写"N 个码"，
  // 全部码在鼠标提示里，下面的刻度看位置（用户 12-05：尺码太长不要都显示）
  const maxChars = options?.maxChars ?? 18
  if ((row.skuMode !== 'BY_SIZE' && row.skuMode !== 'BY_COLOR_SIZE') || !sizes.length) {
    const simple = simpleSpecOfSkus(row.skus)
    return {
      mode: 'simple',
      text: simple.text,
      kind: simple.kind,
      segments: [],
      ticks: [],
    }
  }

  const bySize = new Map<string, BomSku[]>()
  for (const sk of row.skus) {
    if (sk.sizeCode == null) continue
    const list = bySize.get(sk.sizeCode)
    if (list) list.push(sk)
    else bySize.set(sk.sizeCode, [sk])
  }

  interface GroupAcc {
    key: string
    kind: SpecSegmentKind
    label: string
    sizes: string[]
    toneIndex: number
  }
  const groups = new Map<string, GroupAcc>()
  let nextTone = 0
  const tickRaw: { sizeCode: string; kind: SpecSegmentKind; label: string; key: string }[] = []

  for (const sz of sizes) {
    const matched = bySize.get(sz) ?? []
    let kind: SpecSegmentKind
    let label: string
    let key: string

    if (!matched.length) {
      kind = 'missing'
      label = '没配'
      key = '__missing__'
    } else if (row.skuMode === 'BY_SIZE') {
      const sp = normSpec(matched[0]?.skuSpec)
      if (sp) {
        kind = 'spec'
        label = sp
        key = `spec:${sp}`
      } else {
        kind = 'none'
        label = '—'
        key = '__none__'
      }
    } else {
      const distinct = new Set(matched.map((s) => normSpec(s.skuSpec)))
      if (distinct.size > 1) {
        kind = 'mixed'
        label = '各色不同'
        key = '__mixed__'
      } else {
        const only = [...distinct][0] ?? ''
        if (only) {
          kind = 'spec'
          label = only
          key = `spec:${only}`
        } else {
          kind = 'none'
          label = '—'
          key = '__none__'
        }
      }
    }

    let acc = groups.get(key)
    if (!acc) {
      acc = {
        key,
        kind,
        label,
        sizes: [],
        toneIndex: kind === 'spec' ? nextTone++ : -1,
      }
      groups.set(key, acc)
    }
    acc.sizes.push(sz)
    tickRaw.push({ sizeCode: sz, kind, label, key })
  }

  const segments: SpecSegment[] = [...groups.values()].map((acc) => {
    const runs = sizeRunsText(sizes, acc.sizes, { maxRuns: Number.POSITIVE_INFINITY })
    const fits = runs.full.length <= maxChars || !runs.full.includes('、')
    return {
      kind: acc.kind,
      label: acc.label,
      sizes: acc.sizes,
      runsText: fits ? runs.full : `${runs.count} 个码`,
      runsFull: runs.full,
      truncated: !fits,
      toneIndex: acc.toneIndex,
    }
  })

  const ticks: SpecRulerTick[] = tickRaw.map((t) => ({
    sizeCode: t.sizeCode,
    kind: t.kind,
    label: t.label,
    title: `${t.sizeCode}：${t.label}`,
    toneIndex: groups.get(t.key)!.toneIndex,
  }))

  if (segments.length <= 1) {
    const only = segments[0]
    return {
      mode: 'simple',
      text: only ? only.label : '—',
      kind: only ? only.kind : 'none',
      segments,
      ticks,
    }
  }

  return {
    mode: 'segmented',
    text: segments.map((s) => `${s.label} ${s.runsFull}`).join('；'),
    kind: 'spec',
    segments,
    ticks,
  }
}

// ---------- 3. 精确十进制与成本计算（和后端 CostCalculator / Num 一致） ----------

interface Decimal {
  unscaled: bigint
  scale: number
}

/** 把有限数字或十进制字符串精确解析为 unscaled * 10^(-scale)，避免浮点乘法的二进制误差 */
export function parseDecimal(value: number | string | null | undefined): Decimal | null {
  if (value == null) return null
  let str: string
  if (typeof value === 'number') {
    if (!Number.isFinite(value)) return null
    str = String(value)
  } else {
    str = value.trim()
    if (!str || !Number.isFinite(Number(str))) return null
  }
  const m = /^([+-]?)(\d+)(?:\.(\d*))?(?:[eE]([+-]?\d+))?$/.exec(str)
    ?? /^([+-]?)()\.(\d+)(?:[eE]([+-]?\d+))?$/.exec(str)
  if (!m) return null
  const sign = m[1] === '-' ? -1n : 1n
  const intPart = m[2] || '0'
  const fracPart = m[3] || ''
  const exp = m[4] ? Number(m[4]) : 0
  const digits = (intPart + fracPart).replace(/^0+(?=\d)/, '') || '0'
  let scale = fracPart.length - exp
  let unscaled = BigInt(digits) * sign
  if (scale < 0) {
    unscaled *= 10n ** BigInt(-scale)
    scale = 0
  }
  return { unscaled, scale }
}

/** 四舍五入（HALF_UP，离 0 远的一边）到分（整数分 BigInt），和 Java Num.money 一致 */
export function roundDecimalToCents(dec: Decimal): bigint {
  if (dec.scale <= 2) {
    return dec.unscaled * (10n ** BigInt(2 - dec.scale))
  }
  const divisor = 10n ** BigInt(dec.scale - 2)
  const neg = dec.unscaled < 0n
  const abs = neg ? -dec.unscaled : dec.unscaled
  const cents = (abs + divisor / 2n) / divisor
  return neg ? -cents : cents
}

/** 把两个精确小数相加（保留最高精度） */
function addDecimals(a: Decimal, b: Decimal): Decimal {
  if (a.scale === b.scale) return { unscaled: a.unscaled + b.unscaled, scale: a.scale }
  if (a.scale > b.scale) {
    return { unscaled: a.unscaled + b.unscaled * (10n ** BigInt(a.scale - b.scale)), scale: a.scale }
  }
  return { unscaled: a.unscaled * (10n ** BigInt(b.scale - a.scale)) + b.unscaled, scale: b.scale }
}

export function centsToYuan(cents: bigint): number {
  return Number(cents) / 100
}

/** 取某一行在指定颜色、基码下命中的那条配料，和后端 CostCalculator.pick 一致 */
export function pickCostSku(
  row: Pick<BomItem, 'skuMode' | 'skus'>,
  colorId: string | null,
  baseSize: string,
): BomSku | null {
  const byColor = row.skuMode === 'BY_COLOR' || row.skuMode === 'BY_COLOR_SIZE'
  const bySize = row.skuMode === 'BY_SIZE' || row.skuMode === 'BY_COLOR_SIZE'
  return (
    row.skus.find(
      (s) => (!byColor || s.colorId === colorId) && (!bySize || s.sizeCode === baseSize),
    ) ?? null
  )
}

/** 配料上是否有任何一条设置了单独单价 */
export function hasSkuRefPrice(row: Pick<BomItem, 'skus'>): boolean {
  return row.skus.some((s) => s.refPrice != null)
}

/** 行上用于显示的参考单价：配料有单独单价时优先取基码/首色命中配料的价，没有再退到其他配料或行单价 */
export function displayRefPrice(
  row: Pick<BomItem, 'skuMode' | 'skus' | 'refPrice'>,
  firstColorId: string | null,
  baseSize: string,
): number | null {
  const picked = pickCostSku(row, firstColorId, baseSize)
  if (picked?.refPrice != null) return picked.refPrice
  if (row.refPrice != null) return row.refPrice
  const anySku = row.skus.find((s) => s.refPrice != null)
  return anySku?.refPrice ?? null
}

/**
 * 一行 BOM 的单件成本（单位：整数分 BigInt）；非自购、没填基码用量或没单价返回 null。
 * 算法与后端 CostCalculator.rowUnitCost 完全一致：
 *   usage × (100 + lossPct) / 100 × price，HALF_UP 到分
 */
export function rowCostCents(
  row: Pick<BomItem, 'source' | 'skuMode' | 'skus' | 'usageMode' | 'usageQty' | 'sizeUsages' | 'lossPct' | 'refPrice'>,
  firstColorId: string | null,
  baseSize: string,
): bigint | null {
  if (row.source !== 'PURCHASE') return null
  const rawUsage = row.usageMode === 'BY_SIZE' ? (row.sizeUsages[baseSize] ?? null) : row.usageQty
  const usage = parseDecimal(rawUsage)
  if (!usage) return null

  const picked = pickCostSku(row, firstColorId, baseSize)
  const rawPrice = picked?.refPrice ?? row.refPrice ?? null
  const price = parseDecimal(rawPrice)
  if (!price) return null

  const loss = parseDecimal(row.lossPct ?? 0) ?? { unscaled: 0n, scale: 0 }
  const hundred = 100n * (10n ** BigInt(loss.scale))
  const factorUnscaled = hundred + loss.unscaled
  const factorScale = loss.scale + 2

  return roundDecimalToCents({
    unscaled: usage.unscaled * factorUnscaled * price.unscaled,
    scale: usage.scale + factorScale + price.scale,
  })
}

/** 几行 BOM 的单件成本小计（每行先到分再加），单位：整数分 BigInt */
export function sumRowsCostCents(
  rows: readonly Pick<BomItem, 'source' | 'skuMode' | 'skus' | 'usageMode' | 'usageQty' | 'sizeUsages' | 'lossPct' | 'refPrice'>[],
  firstColorId: string | null,
  baseSize: string,
): bigint {
  let total = 0n
  for (const row of rows) {
    total += rowCostCents(row, firstColorId, baseSize) ?? 0n
  }
  return total
}

export interface BomCostContext {
  firstColorId: string | null
  baseSize: string
  /** 核价数据是否已加载就绪；false 时加工费和其他费用为 null，合计不含加工费 */
  costReady: boolean
  costMode?: CostMode
  buyPrice?: number | null
  buyPriceDefault?: number | null
  laborPrice?: number | null
  costItems?: readonly { amount?: number | null }[]
}

export interface BomCostSummary {
  fabricCents: bigint
  trimCents: bigint
  laborCents: bigint | null
  otherCents: bigint | null
  totalCents: bigint
  fabric: number
  trim: number
  labor: number | null
  other: number | null
  total: number
  includesLabor: boolean
}

/**
 * 整单预估单件成本汇总（RFC 030 §3），和后端 CostCalculator.compute 算法一致：
 * - FABRIC / LINING 算面料，其余算辅料；每行四舍五入到分再加
 * - 加工费：costMode === 'BUY' 取 buyPrice ?? buyPriceDefault ?? 0，否则 laborPrice ?? 0
 * - 其他费用：costItems 的 amount 相加后四舍五入到分
 * - costReady = false 时 labor / other 为 null，total 仅含面料 + 辅料
 */
export function bomCostSummary(
  rows: readonly Pick<BomItem, 'materialType' | 'source' | 'skuMode' | 'skus' | 'usageMode' | 'usageQty' | 'sizeUsages' | 'lossPct' | 'refPrice'>[],
  ctx: BomCostContext,
): BomCostSummary {
  let fabricCents = 0n
  let trimCents = 0n
  for (const row of rows) {
    const cents = rowCostCents(row, ctx.firstColorId, ctx.baseSize)
    if (cents == null) continue
    if (FABRIC_MATERIAL_TYPES.has(row.materialType)) fabricCents += cents
    else trimCents += cents
  }

  if (!ctx.costReady) {
    const totalCents = fabricCents + trimCents
    return {
      fabricCents,
      trimCents,
      laborCents: null,
      otherCents: null,
      totalCents,
      fabric: centsToYuan(fabricCents),
      trim: centsToYuan(trimCents),
      labor: null,
      other: null,
      total: centsToYuan(totalCents),
      includesLabor: false,
    }
  }

  const rawLabor =
    ctx.costMode === 'BUY'
      ? (ctx.buyPrice ?? ctx.buyPriceDefault ?? 0)
      : (ctx.laborPrice ?? 0)
  const laborDec = parseDecimal(rawLabor) ?? { unscaled: 0n, scale: 0 }
  const laborCents = roundDecimalToCents(laborDec)

  let otherDec: Decimal = { unscaled: 0n, scale: 0 }
  for (const item of ctx.costItems ?? []) {
    const d = parseDecimal(item.amount)
    if (d) otherDec = addDecimals(otherDec, d)
  }
  const otherCents = roundDecimalToCents(otherDec)

  const totalCents = fabricCents + trimCents + laborCents + otherCents
  return {
    fabricCents,
    trimCents,
    laborCents,
    otherCents,
    totalCents,
    fabric: centsToYuan(fabricCents),
    trim: centsToYuan(trimCents),
    labor: centsToYuan(laborCents),
    other: centsToYuan(otherCents),
    total: centsToYuan(totalCents),
    includesLabor: true,
  }
}

// ---------- 4. 行内校验与往下填 ----------

export type InlineNumberValidation =
  | { ok: true; value: number | null }
  | { ok: false; message: string }

/** 校验行内数字输入（用量 4 位、损耗 0–100 且 2 位、单价 4 位） */
export function validateInlineNumber(
  raw: string,
  field: 'usage' | 'loss' | 'price',
): InlineNumberValidation {
  const trimmed = raw.trim()
  if (!trimmed) {
    return { ok: true, value: field === 'loss' ? 0 : null }
  }
  const normalized = trimmed.startsWith('.') ? `0${trimmed}` : trimmed
  if (!/^[+-]?(\d+(\.\d*)?)$/.test(normalized) || !Number.isFinite(Number(normalized))) {
    return { ok: false, message: '只能填数字' }
  }
  const num = Number(normalized)
  if (num < 0) {
    return { ok: false, message: '只能填不小于 0 的数字' }
  }
  if (field === 'loss') {
    if (!/^(100(\.0{1,2})?|\d{1,2}(\.\d{1,2})?)$/.test(normalized)) {
      return { ok: false, message: '损耗只能填 0 到 100，最多 2 位小数' }
    }
    return { ok: true, value: num }
  }
  if (field === 'usage') {
    if (!/^\d{1,8}(\.\d{1,4})?$/.test(normalized)) {
      return { ok: false, message: '用量只能填不小于 0 的数字，最多 4 位小数' }
    }
    return { ok: true, value: num }
  }
  if (!/^\d{1,10}(\.\d{1,4})?$/.test(normalized)) {
    return { ok: false, message: '单价只能填不小于 0 的数字，最多 4 位小数' }
  }
  return { ok: true, value: num }
}

export type FillDownSkipReason = 'by_size' | 'sku_price'

export interface FillDownPlan<T extends Pick<BomItem, 'id' | 'usageMode' | 'skus'> = BomItem> {
  targets: T[]
  skipped: { row: T; reason: FillDownSkipReason }[]
  noRowsBelow: boolean
}

/**
 * 规划同一块内往下填（RFC 030 §1）：
 * - usage：跳过 usageMode === 'BY_SIZE' 的行
 * - price：跳过配料有单独单价的行
 * - loss / remark：下面所有行都填
 */
export function planFillDown<T extends Pick<BomItem, 'id' | 'usageMode' | 'skus'>>(
  rows: readonly T[],
  fromRow: T,
  field: BomInlineField,
): FillDownPlan<T> {
  const idx = rows.findIndex((r) => r === fromRow || r.id === fromRow.id)
  if (idx === -1 || idx >= rows.length - 1) {
    return { targets: [], skipped: [], noRowsBelow: true }
  }
  const below = rows.slice(idx + 1)
  const targets: T[] = []
  const skipped: { row: T; reason: FillDownSkipReason }[] = []

  for (const row of below) {
    if (field === 'usage' && row.usageMode === 'BY_SIZE') {
      skipped.push({ row, reason: 'by_size' })
    } else if (field === 'price' && hasSkuRefPrice(row)) {
      skipped.push({ row, reason: 'sku_price' })
    } else {
      targets.push(row)
    }
  }

  return { targets, skipped, noRowsBelow: false }
}

const INLINE_FIELD_LABEL: Record<BomInlineField, string> = {
  usage: '用量',
  loss: '损耗',
  price: '单价',
  remark: '备注',
}

export function formatFillDownMessage(
  field: BomInlineField,
  valueText: string,
  plan: FillDownPlan,
): { ok: boolean; text: string } {
  if (plan.noRowsBelow) return { ok: false, text: '下面没有行了' }
  const label = INLINE_FIELD_LABEL[field]
  if (!plan.targets.length) {
    if (field === 'usage') return { ok: false, text: '下面的行都是分码的，没填' }
    if (field === 'price') return { ok: false, text: '下面的行都有配料单独单价，没填' }
    return { ok: false, text: '没有可填的行' }
  }
  let text = `往下 ${plan.targets.length} 行的${label}都填成 ${valueText}`
  if (plan.skipped.length) {
    if (field === 'usage') text += `，${plan.skipped.length} 行是分码的没填`
    else if (field === 'price') text += `，${plan.skipped.length} 行有配料单独单价没填`
  }
  return { ok: true, text }
}

// ---------- 5. 从别的款复制 ----------

export interface CopyTarget {
  colors: readonly ColorOption[]
  sizes: readonly string[]
}

export interface CopyRowsResult {
  rows: BomItem[]
  /** 有目标款色没对上的行数（按 RFC 030 §5 提示） */
  unmatchedColorRows: number
  /** 有目标尺码没对上的行数 */
  unmatchedSizeRows: number
}

/**
 * 从别的款复制 BOM 行并按当前款的颜色、尺码对齐（RFC 030 §5）：
 * - 来源款有而当前款没有的颜色、尺码丢掉
 * - 当前款有而来源款没配的颜色、尺码留空
 * - 分码用量只保留当前款有的尺码
 */
export function copyRowsFromPack(
  sourceRows: readonly BomItem[],
  target: CopyTarget,
  nextId: () => string,
): CopyRowsResult {
  const colorMap = new Map(target.colors.map((c, idx) => [c.id, { color: c, idx }]))
  const sizeIndex = new Map(target.sizes.map((sz, idx) => [sz, idx]))

  const rows: BomItem[] = []
  let unmatchedColorRows = 0
  let unmatchedSizeRows = 0

  for (const src of sourceRows) {
    const sizeUsages: Record<string, number> = {}
    if (src.usageMode === 'BY_SIZE') {
      for (const sz of target.sizes) {
        if (src.sizeUsages[sz] != null) sizeUsages[sz] = src.sizeUsages[sz]!
      }
    }

    let skus: BomSku[]
    let colorMissing = false
    let sizeMissing = false

    if (src.skuMode === 'FIXED') {
      skus = src.skus.map((sk) => cloneData(sk))
    } else if (src.skuMode === 'BY_COLOR') {
      skus = src.skus
        .filter((sk) => sk.colorId != null && colorMap.has(sk.colorId))
        .map((sk) => {
          const { color } = colorMap.get(sk.colorId!)!
          return {
            ...cloneData(sk),
            colorCode: color.code,
            colorName: color.name,
            colorHex: color.hex,
          }
        })
        .sort((a, b) => (colorMap.get(a.colorId!)?.idx ?? 0) - (colorMap.get(b.colorId!)?.idx ?? 0))

      const keptColors = new Set(skus.map((s) => s.colorId))
      colorMissing = target.colors.some((c) => !keptColors.has(c.id))
    } else if (src.skuMode === 'BY_SIZE') {
      skus = src.skus
        .filter((sk) => sk.sizeCode != null && sizeIndex.has(sk.sizeCode))
        .map((sk) => cloneData(sk))
        .sort((a, b) => (sizeIndex.get(a.sizeCode!) ?? 0) - (sizeIndex.get(b.sizeCode!) ?? 0))

      const keptSizes = new Set(skus.map((s) => s.sizeCode))
      sizeMissing = target.sizes.some((sz) => !keptSizes.has(sz))
    } else {
      // BY_COLOR_SIZE
      skus = src.skus
        .filter(
          (sk) =>
            sk.colorId != null &&
            colorMap.has(sk.colorId) &&
            sk.sizeCode != null &&
            sizeIndex.has(sk.sizeCode),
        )
        .map((sk) => {
          const { color } = colorMap.get(sk.colorId!)!
          return {
            ...cloneData(sk),
            colorCode: color.code,
            colorName: color.name,
            colorHex: color.hex,
          }
        })
        .sort((a, b) => {
          const cd = (colorMap.get(a.colorId!)?.idx ?? 0) - (colorMap.get(b.colorId!)?.idx ?? 0)
          return cd !== 0 ? cd : (sizeIndex.get(a.sizeCode!) ?? 0) - (sizeIndex.get(b.sizeCode!) ?? 0)
        })

      const srcColorIds = new Set(src.skus.map((s) => s.colorId).filter((id): id is string => id != null))
      const srcSizes = new Set(src.skus.map((s) => s.sizeCode).filter((sz): sz is string => sz != null))
      const keptPairs = new Set(skus.map((s) => colorSizeKey(s.colorId!, s.sizeCode!)))
      const keptSizes = new Set(skus.map((s) => s.sizeCode))

      colorMissing =
        target.colors.some((c) => !srcColorIds.has(c.id)) ||
        target.colors.some((c) =>
          target.sizes.some((sz) => srcSizes.has(sz) && !keptPairs.has(colorSizeKey(c.id, sz))),
        )
      sizeMissing = target.sizes.some((sz) => !keptSizes.has(sz))
    }

    if (colorMissing) unmatchedColorRows++
    if (sizeMissing) unmatchedSizeRows++

    rows.push({
      id: nextId(),
      seq: 0,
      part: src.part,
      materialId: src.materialId,
      materialCode: src.materialCode,
      materialName: src.materialName,
      materialType: src.materialType,
      materialStatus: src.materialStatus,
      skuMode: src.skuMode,
      usageMode: src.usageMode,
      usageQty: src.usageMode === 'UNIFORM' ? src.usageQty : null,
      sizeUsages,
      unit: src.unit,
      lossPct: src.lossPct,
      source: src.source,
      supplierId: src.supplierId,
      supplierName: src.supplierName,
      refPrice: src.refPrice ?? null,
      priceSourceId: src.priceSourceId,
      priceTaxIncluded: src.priceTaxIncluded,
      priceFreightIncluded: src.priceFreightIncluded,
      remark: src.remark,
      skus,
      unitCost: null,
      image: src.image ? cloneData(src.image) : null,
    })
  }

  return { rows, unmatchedColorRows, unmatchedSizeRows }
}

/** 从别的款复制时的默认版本：最新生效版 > 最新草稿 > 列表第一个（均按版本号从高到低） */
export function pickDefaultCopyPackId(packs: readonly Pick<TechPackBrief, 'id' | 'status' | 'version'>[]): string | null {
  if (!packs.length) return null
  const ordered = [...packs].sort((a, b) => b.version - a.version)
  return (
    ordered.find((p) => p.status === 'EFFECTIVE')?.id ??
    ordered.find((p) => p.status === 'DRAFT')?.id ??
    ordered[0]?.id ??
    null
  )
}

export interface RecentCopyStyle {
  id: string
  code: string
  name: string
}

/** 把刚复制过的款排到最前，去重并保留最多 limit 条（默认 5 条） */
export function pushRecentStyle(
  current: readonly RecentCopyStyle[],
  entry: RecentCopyStyle,
  limit = 5,
): RecentCopyStyle[] {
  return [entry, ...current.filter((item) => item.id !== entry.id)].slice(0, limit)
}

// ---------- 6. 按尺码拆分与表格内按码换规格 ----------

/** 固定 → 随尺码：每个码带上原固定的 SKU 和 refPrice */
export function splitSkusBySize(
  row: Pick<BomItem, 'skus'>,
  sizes: readonly string[],
): BomSku[] {
  const fixed = row.skus[0]
  if (!fixed || !sizes.length) return []
  return sizes.map((sizeCode) => ({
    ...cloneData(fixed),
    colorId: null,
    colorCode: null,
    colorName: null,
    colorHex: null,
    sizeCode,
  }))
}

/** 随款色 → 随款色和尺码：每个已配颜色的 SKU 带到该色每个码，保留 refPrice；没配的颜色留空 */
export function splitColorSkusBySize(
  row: Pick<BomItem, 'skus'>,
  sizes: readonly string[],
): BomSku[] {
  if (!sizes.length) return []
  const result: BomSku[] = []
  for (const sk of row.skus) {
    if (sk.colorId == null) continue
    for (const sizeCode of sizes) {
      result.push({
        ...cloneData(sk),
        sizeCode,
      })
    }
  }
  return result
}

export interface RowSpecSwapResult {
  skuMode: BomSkuMode
  skus: BomSku[]
  updatedCount: number
  ok: boolean
  message: string
}

function buildBomSkuFromMaterial(
  sku: MaterialGroupPickSku,
  color: ColorOption | null,
  sizeCode: string | null,
  oldImage: BomSku['image'],
): BomSku {
  return {
    colorId: color?.id ?? null,
    colorCode: color?.code ?? null,
    colorName: color?.name ?? null,
    colorHex: color?.hex ?? null,
    sizeCode,
    materialSkuId: sku.id,
    skuCode: sku.code,
    skuColorId: sku.colorId,
    skuColorName: sku.colorName,
    skuColorHex: sku.colorHex,
    skuSpec: sku.spec,
    skuStatus: sku.status === 0 ? 0 : 1,
    refPrice: null,
    image: oldImage,
  }
}

/**
 * 规格列弹层里把指定尺码换成 targetSpec（RFC 030 §2 + RFC 028 #14）：
 * - FIXED 首次换规格 → 先 splitSkusBySize 变成 BY_SIZE，再同颜色换 SKU
 * - BY_COLOR 首次换规格 → 先 splitColorSkusBySize 变成 BY_COLOR_SIZE，再调用 planSpecSwap
 * - 找不到对应颜色 + 规格启用 SKU 的格子不动并报提示；如果一个格子都没换上，保持原 skuMode 与 skus 不变
 */
export function applySpecSwapToRow(params: {
  row: Pick<BomItem, 'skuMode' | 'skus' | 'image'>
  sizes: readonly string[]
  colors: readonly ColorOption[]
  materialSkus: readonly MaterialGroupPickSku[]
  targetSizes: readonly string[]
  targetSpec: string
}): RowSpecSwapResult {
  const { row, sizes, colors, materialSkus, targetSizes } = params
  const targetSpec = normSpec(params.targetSpec)
  const targetSet = new Set(targetSizes)
  const orderedTargetSizes = sizes.filter((sz) => targetSet.has(sz))

  if (!targetSpec || !orderedTargetSizes.length) {
    return { skuMode: row.skuMode, skus: row.skus, updatedCount: 0, ok: true, message: '' }
  }

  const skuById = new Map(materialSkus.map((s) => [s.id, s]))
  const enabledSkus = materialSkus.filter((s) => s.status === 1)

  if (row.skuMode === 'FIXED' || row.skuMode === 'BY_SIZE') {
    const baseSkus = row.skuMode === 'FIXED' ? splitSkusBySize(row, sizes) : row.skus.map((s) => cloneData(s))
    const bySize = new Map<string, BomSku>()
    for (const sk of baseSkus) {
      if (sk.sizeCode != null) bySize.set(sk.sizeCode, sk)
    }

    // 空格子时的参考颜色：如果已有其他尺码配了 SKU，优先沿用它的颜色；否则若无色物料则 null，否则取首个匹配该规格的启用 SKU
    const existingColorId = (() => {
      for (const sk of bySize.values()) {
        const ms = skuById.get(sk.materialSkuId)
        if (ms) return ms.colorId || null
      }
      return undefined
    })()

    let updatedCount = 0
    const missingSizes: string[] = []

    for (const sz of orderedTargetSizes) {
      const current = bySize.get(sz)
      const currentMs = current ? skuById.get(current.materialSkuId) : undefined
      let hit: MaterialGroupPickSku | undefined
      if (currentMs) {
        const wantColor = currentMs.colorId || null
        hit = enabledSkus.find((s) => (s.colorId || null) === wantColor && normSpec(s.spec) === targetSpec)
      } else if (existingColorId !== undefined) {
        hit = enabledSkus.find((s) => (s.colorId || null) === existingColorId && normSpec(s.spec) === targetSpec)
      } else {
        hit = enabledSkus.find((s) => normSpec(s.spec) === targetSpec)
      }

      if (hit) {
        bySize.set(sz, buildBomSkuFromMaterial(hit, null, sz, current?.image ?? row.image ?? null))
        updatedCount++
      } else {
        missingSizes.push(sz)
      }
    }

    if (updatedCount === 0) {
      const shown = missingSizes.slice(0, 5).join('、')
      const tail = missingSizes.length > 5 ? ` 等 ${missingSizes.length} 个码` : ' '
      return {
        skuMode: row.skuMode,
        skus: row.skus,
        updatedCount: 0,
        ok: false,
        message: `${shown}${tail}没有 ${targetSpec} 这个规格，没改`,
      }
    }

    const nextSkus = sizes.map((sz) => bySize.get(sz)).filter((x): x is BomSku => x != null)
    if (!missingSizes.length) {
      return {
        skuMode: 'BY_SIZE',
        skus: nextSkus,
        updatedCount,
        ok: true,
        message: `${updatedCount} 个码换成 ${targetSpec}`,
      }
    }
    const shown = missingSizes.slice(0, 5).join('、')
    const tail = missingSizes.length > 5 ? ` 等 ${missingSizes.length} 个码` : ' '
    return {
      skuMode: 'BY_SIZE',
      skus: nextSkus,
      updatedCount,
      ok: false,
      message: `${updatedCount} 个码换成 ${targetSpec}；${shown}${tail}没有这个规格，没改`,
    }
  }

  // BY_COLOR 或 BY_COLOR_SIZE
  const baseSkus = row.skuMode === 'BY_COLOR' ? splitColorSkusBySize(row, sizes) : row.skus.map((s) => cloneData(s))
  const byPair = new Map<string, BomSku>()
  const currentSkuIds: Record<string, string | undefined> = {}
  for (const sk of baseSkus) {
    if (sk.colorId != null && sk.sizeCode != null) {
      const key = colorSizeKey(sk.colorId, sk.sizeCode)
      byPair.set(key, sk)
      currentSkuIds[key] = sk.materialSkuId
    }
  }

  const plan: SpecSwapPlan = planSpecSwap({
    sizes: orderedTargetSizes,
    colors: colors.map((c) => ({ id: c.id, name: c.name })),
    skus: materialSkus.map((s) => ({ id: s.id, colorId: s.colorId, spec: s.spec, status: s.status })),
    currentSkuIds,
    targetSpec,
  })

  const updatedEntries = Object.entries(plan.updates)
  const summary = formatSpecSwapSummary(plan, targetSpec)
  if (!updatedEntries.length) {
    return {
      skuMode: row.skuMode,
      skus: row.skus,
      updatedCount: 0,
      ok: summary.ok,
      message: summary.text,
    }
  }

  const colorMap = new Map(colors.map((c) => [c.id, c]))
  for (const [key, skuId] of updatedEntries) {
    const ms = skuById.get(skuId)
    if (!ms) continue
    // key = 'CS:<colorId>:<sizeCode>'（注意 sizeCode 可能含冒号吗？用 split 限 2 段更稳：slice(3) 按首个冒号拆）
    const rest = key.slice(3)
    const sep = rest.indexOf(':')
    const colorId = rest.slice(0, sep)
    const sizeCode = rest.slice(sep + 1)
    const color = colorMap.get(colorId) ?? null
    const old = byPair.get(key)
    byPair.set(key, buildBomSkuFromMaterial(ms, color, sizeCode, old?.image ?? row.image ?? null))
  }

  const nextSkus: BomSku[] = []
  for (const c of colors) {
    for (const sz of sizes) {
      const hit = byPair.get(colorSizeKey(c.id, sz))
      if (hit) nextSkus.push(hit)
    }
  }

  return {
    skuMode: 'BY_COLOR_SIZE',
    skus: nextSkus,
    updatedCount: updatedEntries.length,
    ok: summary.ok,
    message: summary.text,
  }
}

/**
 * 从 BOM 导入对话框的结果转成草稿里的物料清单行。
 * 用 cloneData 深拷（不走 structuredClone），防止页面响应式代理抛出 DataCloneError。
 */
export function buildImportedBomRows(
  items: readonly Omit<BomItem, 'id' | 'seq' | 'unitCost' | 'image'>[],
  nextId: () => string,
): BomItem[] {
  return items.map((item) => ({
    ...cloneData(item),
    id: nextId(),
    seq: 0,
    unitCost: null,
    image: null,
  }))
}
