/**
 * 盘点单明细的纯逻辑（筛选、规格搜索、未填页保行、回车竖向跳格、可见行按账面数填）：
 * 保持纯 TypeScript、不依赖 Vue / Element Plus，node --test 直接运行。
 */

export type CountLineFilter = 'ALL' | 'UNFILLED' | 'DIFF'

export interface CountItemLike {
  materialSkuId: string
  skuCode: string
  materialName: string
  colorName: string | null
  spec: string | null
  bookQty: number
  countedQty: number | null
}

export function liveCountDiff(row: Pick<CountItemLike, 'bookQty' | 'countedQty'>): number | null {
  if (row.countedQty == null) return null
  return Number((row.countedQty - row.bookQty).toFixed(3))
}

export function hasCountDiff(row: Pick<CountItemLike, 'bookQty' | 'countedQty'>): boolean {
  const d = liveCountDiff(row)
  return d !== null && Math.abs(d) > 1e-6
}

/**
 * 盘点单明细筛选：
 * - UNFILLED 页签保留未填实盘的行 + 本轮在未填页改过的行（切页签或保存后再收），避免输完数行立即消失无法填备注
 * - 搜索词按空白/逗号/顿号拆分，同时匹配 SKU 码、物料名、颜色、规格
 */
export function filterCountItems<T extends CountItemLike>(
  items: readonly T[],
  lineFilter: CountLineFilter,
  keyword: string,
  pinnedUnfilledIds?: ReadonlySet<string>,
): T[] {
  let base: readonly T[] = items
  if (lineFilter === 'UNFILLED') {
    base = items.filter((i) => i.countedQty === null || Boolean(pinnedUnfilledIds?.has(i.materialSkuId)))
  } else if (lineFilter === 'DIFF') {
    base = items.filter(hasCountDiff)
  }
  const words = keyword.trim().toUpperCase().split(/[\s,，、]+/).filter(Boolean)
  if (!words.length) return [...base]
  return base.filter((i) =>
    words.every(
      (w) =>
        i.skuCode.toUpperCase().includes(w) ||
        i.materialName.toUpperCase().includes(w) ||
        (i.colorName ?? '').toUpperCase().includes(w) ||
        (i.spec ?? '').toUpperCase().includes(w),
    ),
  )
}

/** 实盘列回车往下、Shift+回车往上：在当前过滤后的列表里找相邻行的 SKU id */
export function adjacentCountSkuId(
  visibleItems: readonly Pick<CountItemLike, 'materialSkuId'>[],
  currentSkuId: string,
  direction: 1 | -1,
): string | null {
  const idx = visibleItems.findIndex((i) => i.materialSkuId === currentSkuId)
  if (idx < 0) return null
  return visibleItems[idx + direction]?.materialSkuId ?? null
}

/** 仅将当前可见的未填行按账面数填入，返回实际填入的 SKU id 列表 */
export function fillVisibleUnfilledWithBook<T extends Pick<CountItemLike, 'materialSkuId' | 'bookQty' | 'countedQty'>>(
  visibleItems: readonly T[],
): string[] {
  const filledIds: string[] = []
  for (const row of visibleItems) {
    if (row.countedQty == null) {
      row.countedQty = row.bookQty
      filledIds.push(row.materialSkuId)
    }
  }
  return filledIds
}
