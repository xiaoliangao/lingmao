/**
 * 采购单表单批量改价、补货单明细筛选纯逻辑（不依赖 Vue / Element Plus，供单测直接运行）。
 */

export interface PriceLineLike {
  price?: number | null
  archivePrice?: number | null
  priceChangeReason: string
  priceTouched: boolean
}

export function isPriceChangedAgainstArchive(price: number | null | undefined, archivePrice: number | null | undefined): boolean {
  if (price == null || archivePrice == null) return false
  return Math.abs(price - archivePrice) > 0.00005
}

/** 批量设置统一单价时，所选行中有几行会与档案现价不同（需要填改价原因） */
export function countLinesNeedingPriceReason(
  rows: readonly Pick<PriceLineLike, 'archivePrice'>[],
  nextPrice: number | null | undefined,
): number {
  if (nextPrice == null) return 0
  return rows.filter((r) => isPriceChangedAgainstArchive(nextPrice, r.archivePrice)).length
}

/** 对单行应用批量单价，并按规则写入改价原因 */
export function applyBatchPriceToLine(line: PriceLineLike, price: number, reason: string): void {
  line.price = price
  line.priceTouched = true
  if (isPriceChangedAgainstArchive(price, line.archivePrice)) {
    line.priceChangeReason = reason.trim()
  }
}

export interface ReorderFilterRowLike {
  skuCode: string
  materialCode: string
  materialName: string
  colorName: string | null
  spec: string | null
  defaultSupplierName: string | null
  supplierIdInput: string | null
  supplierNameInput?: string | null
}

/** 补货单明细搜索与"缺供应商"筛选 */
export function filterReorderRows<T extends ReorderFilterRowLike>(
  rows: readonly T[],
  filter: { keyword: string; onlyMissingSupplier: boolean },
): T[] {
  const base = filter.onlyMissingSupplier ? rows.filter((r) => !r.supplierIdInput) : rows
  const words = filter.keyword.trim().toUpperCase().split(/[\s,，、]+/).filter(Boolean)
  if (!words.length) return [...base]
  return base.filter((r) => {
    const hay = [
      r.skuCode,
      r.materialCode,
      r.materialName,
      r.colorName ?? '',
      r.spec ?? '',
      r.supplierNameInput ?? r.defaultSupplierName ?? '',
    ].map((s) => s.toUpperCase())
    return words.every((w) => hay.some((s) => s.includes(w)))
  })
}
