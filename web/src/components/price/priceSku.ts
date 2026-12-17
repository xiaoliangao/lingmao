/**
 * 价格档案按物料翻页拉取全部启用 SKU，以及下拉本地过滤（issue #28）。
 * 不依赖 Vue / Element Plus，供单测直接运行。
 */

export const SKU_PAGE_SIZE = 500
export const SKU_MAX_PAGES = 20

export interface MaterialSkuPageItem {
  skuId: string
  materialId: string
}

export interface MaterialSkuPageResult<T> {
  list: readonly T[]
  total: number
}

/**
 * 按 materialId 逐页取全启用 SKU，直到本页不满页、累计已取条数达到 total，或达到最大页数上限。
 * 任一页返回后若 isCurrent() 为 false（换了物料或关闭了弹窗），立即丢弃并返回 null。
 */
export async function fetchAllMaterialSkus<T extends MaterialSkuPageItem>(
  materialId: string,
  fetchPage: (params: { materialId: string; page: number; size: number }) => Promise<MaterialSkuPageResult<T>>,
  isCurrent: () => boolean,
): Promise<T[] | null> {
  const collected: T[] = []
  const seen = new Set<string>()
  let fetched = 0
  for (let page = 1; page <= SKU_MAX_PAGES; page++) {
    const result = await fetchPage({ materialId, page, size: SKU_PAGE_SIZE })
    if (!isCurrent()) return null
    const list = result.list
    fetched += list.length
    for (const row of list) {
      if (row.materialId !== materialId || seen.has(row.skuId)) continue
      seen.add(row.skuId)
      collected.push(row)
    }
    if (list.length < SKU_PAGE_SIZE || fetched >= result.total) break
  }
  return isCurrent() ? collected : null
}

/** 按空格分隔的多词过滤 SKU 选项，同时匹配显示名（颜色 · 规格）与 SKU 编码（忽略大小写） */
export function filterSkuOptions<T extends { label: string; code: string }>(
  options: readonly T[],
  keyword: string,
): T[] {
  const words = keyword.trim().toLowerCase().split(/\s+/).filter(Boolean)
  if (!words.length) return [...options]
  return options.filter((o) => {
    const label = o.label.toLowerCase()
    const code = o.code.toLowerCase()
    return words.every((w) => label.includes(w) || code.includes(w))
  })
}
