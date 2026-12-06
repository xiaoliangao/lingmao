/**
 * 物料出入库、待到料相关纯逻辑（拆缸号剩余数、领料按可领数填、调拨按库存填、幂等键、批量跟进载荷）：
 * 保持纯 TypeScript、不依赖 Vue / Element Plus，node --test 直接运行。
 */

function round3(n: number): number {
  return Math.round(n * 1000) / 1000
}

/** 拆缸号新加一行自动填入的剩余数：max(0, 上限 - 同一来源行当前合计)，保留 3 位小数 */
export function remainingLotQty(limit: number | null | undefined, currentGroupTotal: number): number {
  if (limit == null) return 0
  return round3(Math.max(0, limit - currentGroupTotal))
}

/** 领料「按可领数填」：按 SKU 扣减可用出仓库存，每行取 min(还差, 剩余库存)；库存未取到（null）时按还差填 */
export function planIssuableQtys(
  rows: readonly { materialSkuId: string; suggestQty: number; stockQty: number | null }[],
): number[] {
  const remaining = new Map<string, number | null>()
  for (const r of rows) {
    if (!remaining.has(r.materialSkuId)) {
      remaining.set(r.materialSkuId, r.stockQty == null ? null : Math.max(0, r.stockQty))
    }
  }
  return rows.map((r) => {
    const need = Math.max(0, r.suggestQty)
    const avail = remaining.get(r.materialSkuId)
    if (avail == null) return round3(need)
    const take = round3(Math.min(need, avail))
    remaining.set(r.materialSkuId, round3(Math.max(0, avail - take)))
    return take
  })
}

/** 调拨「按库存填」：同一 SKU 多行时按行顺序分摊可用出仓库存，<= 0 返回 null（不填 0） */
export function planStockFillQtys(
  rows: readonly { materialSkuId: string; fromStockQty: number | null }[],
): (number | null)[] {
  const remaining = new Map<string, number>()
  for (const r of rows) {
    if (!remaining.has(r.materialSkuId)) {
      remaining.set(r.materialSkuId, r.fromStockQty != null && r.fromStockQty > 0 ? r.fromStockQty : 0)
    }
  }
  return rows.map((r) => {
    const avail = remaining.get(r.materialSkuId) ?? 0
    if (avail <= 0) return null
    const take = round3(avail)
    remaining.set(r.materialSkuId, 0)
    return take > 0 ? take : null
  })
}

/** 源单生成草稿 / 待到料批量入库的幂等分桶键：带上排序后的明细行 id，同 PO 不同行组合不串单 */
export function sourceActionBucketKey(
  sourceKind: string,
  sourceId: string | null | undefined,
  docType: string,
  itemIds?: readonly string[] | null,
): string {
  const sorted = itemIds?.length ? [...itemIds].sort().join(',') : ''
  return `${sourceKind}:${sourceId ?? ''}:${docType}:${sorted}`
}

/** 待到料「批量跟进」单行请求体：预计到货留空且未勾清空时保留原值，勾清空传 null；备注留空保留原值 */
export function buildBatchFollowPayload(
  row: { expectDate: string | null; followNote: string | null },
  input: { expectDate: string | null; clearExpect: boolean; followNote: string },
): { expectDate: string | null; followNote: string | null } {
  const expectDate = input.clearExpect ? null : (input.expectDate || row.expectDate)
  const note = input.followNote.trim()
  const followNote = note ? note : row.followNote
  return { expectDate, followNote }
}
