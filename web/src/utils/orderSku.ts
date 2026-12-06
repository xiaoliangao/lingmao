/** SKU 行是保存的单位；批量输入只在显式应用时修改它们。 */
export interface SkuValues {
  price?: number | null
  lineDueDate: string | null
  remark: string | null
}
export interface SkuFormRow extends SkuValues { styleSkuId: string; qty: number }
export const MAX_UNIT_PRICE = 9999999999.9999
export const MAX_ORDER_QTY = 2147483647
const MAX_AMOUNT_CENTS = 99999999999999n

export function hydrateSkuValues(rows: readonly (SkuValues & { styleSkuId: string })[]): Record<string, SkuValues> {
  return Object.fromEntries(rows.map(({ styleSkuId, price, lineDueDate, remark }) => [styleSkuId, { price, lineDueDate, remark }]))
}

export function buildSkuRows(ids: readonly string[], qtys: Record<string, number>, values: Record<string, SkuValues>): SkuFormRow[] {
  return ids.flatMap((styleSkuId) => {
    const qty = qtys[styleSkuId] ?? 0
    if (qty <= 0) return []
    return [{ styleSkuId, qty, ...(values[styleSkuId] ?? { price: null, lineDueDate: null, remark: null }) }]
  })
}

export function applySkuValues(values: Record<string, SkuValues>, ids: readonly string[], patch: Partial<SkuValues>): void {
  for (const id of ids) values[id] = { ...(values[id] ?? { price: null, lineDueDate: null, remark: null }), ...patch }
}

/** 这些 SKU 是否已有 2 个以上不同的非空单价（混合单价不自动覆盖，防止误改各格单独设的价） */
export function hasMixedPrices(ids: readonly string[], values: Record<string, SkuValues>): boolean {
  const distinct = new Set<number>()
  for (const id of ids) {
    const p = values[id]?.price
    if (p != null) {
      distinct.add(p)
      if (distinct.size > 1) return true
    }
  }
  return false
}

/**
 * 修改整款或单尺码顶部单价时直接同步到对应 SKU：
 * 若各格当前都是同一单价或均为空，直接生效；若各格已有不同单价，不覆盖（返回 false，需点「应用」）。
 */
export function syncUniformPrice(
  values: Record<string, SkuValues>,
  ids: readonly string[],
  nextPrice: number | null,
): boolean {
  if (hasMixedPrices(ids, values)) return false
  applySkuValues(values, ids, { price: nextPrice })
  return true
}

/** 订单从 Excel 填数后的结果摘要 */
export function formatExcelFillSummary(skuCount: number, addedStyles: number, updatedStyles: number): string {
  const parts: string[] = []
  if (addedStyles > 0) parts.push(`新增 ${addedStyles} 款`)
  if (updatedStyles > 0) parts.push(`更新 ${updatedStyles} 款`)
  if (!parts.length) return `填了 ${skuCount} 个 SKU`
  return `${parts.join('、')}，共填了 ${skuCount} 个 SKU`
}

/** 排单单块「填余量」：每格取 max(0, 订单余量 - 同款其余工厂块已填数) */
export function computeScheduleRemainQtys(
  skus: readonly { orderItemId: string; remainQty: number }[],
  otherBlocksQtys: readonly Record<string, number>[],
): Record<string, number> {
  const out: Record<string, number> = {}
  for (const sku of skus) {
    const used = otherBlocksQtys.reduce((sum, qtys) => sum + Math.max(0, qtys[sku.orderItemId] ?? 0), 0)
    out[sku.orderItemId] = Math.max(0, sku.remainQty - used)
  }
  return out
}

/** JSON 容量以内，用整数分计算每行四位单价 × 件数后的 HALF_UP 两位金额。 */
export function lineAmountCents(price: number, qty: number): bigint {
  const scaled = BigInt(Math.round(price * 10000))
  return (scaled * BigInt(qty) + 50n) / 100n
}

export function validateOrderCapacity(rows: readonly SkuFormRow[]): string | null {
  let qty = 0
  let cents = 0n
  for (const row of rows) {
    if (!Number.isSafeInteger(row.qty) || row.qty <= 0 || row.qty > MAX_ORDER_QTY) return '件数必须为不超过 2147483647 的正整数'
    qty += row.qty
    if (qty > MAX_ORDER_QTY) return '整单件数不能超过 2147483647'
    if (row.price == null) continue
    if (!Number.isFinite(row.price) || row.price < 0 || row.price > MAX_UNIT_PRICE) return '单价必须在 0 至 9999999999.9999 之间'
    const amount = lineAmountCents(row.price, row.qty)
    if (amount > MAX_AMOUNT_CENTS) return '单行金额不能超过 999999999999.99'
    cents += amount
    if (cents > MAX_AMOUNT_CENTS) return '整单金额不能超过 999999999999.99'
  }
  return null
}
