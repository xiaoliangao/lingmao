/**
 * 价格档案按物料翻页拉取启用 SKU，以及下拉本地过滤（issue #28、#33）。
 * 第 1 页（或续取起始页）回来后若 total 有效，剩余页按并发上限同时拉取，并严格按页序合并、
 * 去重与过滤非目标物料；total 异常时退化为逐页拉取，遇到空页、不满页或整页重复立即停止。
 * 不依赖 Vue / Element Plus，供单测直接运行。
 */

export const SKU_PAGE_SIZE = 500
/** 单轮最多拉取页数（100 页 × 500 = 50,000 个）；超出后由界面提示并提供「再取」续拉 */
export const SKU_MAX_PAGES = 100
/** 已知 total 后并发拉取剩余页的上限 */
export const SKU_FETCH_CONCURRENCY = 4

export interface MaterialSkuPageItem {
  skuId: string
  materialId: string
}

export interface MaterialSkuPageResult<T> {
  list: readonly T[]
  total: number
}

export interface MaterialSkuProgress<T> {
  items: readonly T[]
  /** 服务端声明的总数；缺失、负数、NaN 等非正常数值时为 null */
  total: number | null
  /** 已按页序提交完成的最后页码 */
  loadedPages: number
  /** 已按页序累计拉取的原始行数（含非目标物料与重复行，用于判断是否已覆盖 total） */
  fetchedCount: number
  /** 下一轮续取的起始页码 */
  nextPage: number
}

export interface MaterialSkuFetchResult<T> extends MaterialSkuProgress<T> {
  /** 本轮达到页数上限且尚未取全（界面据此提示并提供「再取」） */
  hasMore: boolean
}

export interface MaterialSkuCursor<T> {
  items?: readonly T[]
  total?: number | null
  loadedPages?: number
  fetchedCount?: number
  nextPage?: number
}

export interface FetchMaterialSkusOptions<T> {
  maxPages?: number
  concurrency?: number
  /** 从上一轮结果或中断前的进度继续往后取 */
  cursor?: MaterialSkuCursor<T> | null
  /** 每按页序合并完新页后回调，便于下拉先展示已取到的 SKU 并更新进度 */
  onProgress?: (progress: MaterialSkuProgress<T>) => void
}

function validTotal(value: unknown): number | null {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? value : null
}

/**
 * 按 materialId 拉取一轮启用 SKU（默认最多 100 页 / 50,000 个）。
 * 任一时刻 isCurrent() 为 false（换了物料或关闭了弹窗），立即丢弃并返回 null。
 */
export async function fetchAllMaterialSkus<T extends MaterialSkuPageItem>(
  materialId: string,
  fetchPage: (params: { materialId: string; page: number; size: number }) => Promise<MaterialSkuPageResult<T>>,
  isCurrent: () => boolean,
  options: FetchMaterialSkusOptions<T> = {},
): Promise<MaterialSkuFetchResult<T> | null> {
  if (!isCurrent()) return null

  const maxPages = Math.max(1, Math.floor(options.maxPages ?? SKU_MAX_PAGES))
  const concurrency = Math.max(1, Math.floor(options.concurrency ?? SKU_FETCH_CONCURRENCY))
  const cursor = options.cursor

  const items: T[] = cursor?.items ? [...cursor.items] : []
  const seen = new Set<string>(items.map((row) => row.skuId))
  const seenRaw = new Set<string>(seen)
  const startPage = Math.max(1, Math.floor(cursor?.nextPage ?? 1))
  const roundEndPage = startPage + maxPages - 1

  let nextCommitPage = startPage
  let loadedPages = cursor?.loadedPages ?? startPage - 1
  let fetchedCount = cursor?.fetchedCount ?? 0
  let knownTotal: number | null = validTotal(cursor?.total)
  let stopAtPage = Infinity
  let stoppedEarly = false
  let aborted = false

  const buffer = new Map<number, MaterialSkuPageResult<T>>()

  const emitProgress = () => {
    if (!options.onProgress || !isCurrent()) return
    options.onProgress({
      items: items.slice(),
      total: knownTotal,
      loadedPages,
      fetchedCount,
      nextPage: nextCommitPage,
    })
  }

  const flush = () => {
    let changed = false
    while (nextCommitPage <= stopAtPage && buffer.has(nextCommitPage)) {
      const page = nextCommitPage
      const result = buffer.get(page)!
      buffer.delete(page)

      const list = Array.isArray(result?.list) ? result.list : []
      knownTotal = validTotal(result?.total)
      fetchedCount += list.length
      loadedPages = page
      nextCommitPage = page + 1
      changed = true

      let addedRaw = 0
      for (const row of list) {
        if (!seenRaw.has(row.skuId)) {
          seenRaw.add(row.skuId)
          addedRaw += 1
        }
        if (row.materialId !== materialId || seen.has(row.skuId)) continue
        seen.add(row.skuId)
        items.push(row)
      }

      // 空页、不满页，或整页全是已见过的 SKU（例如服务端忽略 page 重复返回同一页）
      if (list.length < SKU_PAGE_SIZE || addedRaw === 0) {
        stopAtPage = page
        stoppedEarly = true
        break
      }
    }
    if (changed) emitProgress()
  }

  const fetchOne = async (page: number): Promise<boolean> => {
    const result = await fetchPage({ materialId, page, size: SKU_PAGE_SIZE })
    if (!isCurrent() || aborted) return false
    const list = Array.isArray(result?.list) ? result.list : []
    if (list.length < SKU_PAGE_SIZE || list.every((row) => seenRaw.has(row.skuId))) {
      // 即使该页乱序先到，也不再往后调度更大的页码；前面的页仍会按序提交
      stopAtPage = Math.min(stopAtPage, page)
      stoppedEarly = true
    }
    buffer.set(page, result)
    flush()
    return isCurrent() && !aborted
  }

  const doneByTotal = () => knownTotal !== null && fetchedCount >= knownTotal

  try {
    // 1. 先取本轮起始页：尽早展示第一批选项，同时拿到最新 total 决定剩余页数与是否并发
    if (!(await fetchOne(startPage))) return null

    // 2. 继续拉取本轮剩余页
    while (isCurrent() && !stoppedEarly && nextCommitPage <= roundEndPage && !doneByTotal()) {
      if (knownTotal === null) {
        // total 异常时逐页往后取，直到空页、不满页、整页重复或到达本轮上限
        if (!(await fetchOne(nextCommitPage))) return null
        continue
      }

      const remainingPages = Math.ceil((knownTotal - fetchedCount) / SKU_PAGE_SIZE)
      const batchEnd = Math.min(roundEndPage, nextCommitPage + remainingPages - 1)
      if (batchEnd < nextCommitPage) break

      let nextSchedule = nextCommitPage
      const workerCount = Math.min(concurrency, batchEnd - nextCommitPage + 1)
      let active = workerCount
      let settled = false

      await new Promise<void>((resolve, reject) => {
        const done = () => {
          if (!settled && --active === 0) {
            settled = true
            resolve()
          }
        }
        const fail = (err: unknown) => {
          if (settled) return
          settled = true
          aborted = true
          if (!isCurrent()) resolve()
          else reject(err)
        }

        for (let i = 0; i < workerCount; i++) {
          void (async () => {
            try {
              while (isCurrent() && !aborted) {
                const page = nextSchedule
                const liveEnd = knownTotal !== null
                  ? Math.min(
                      batchEnd,
                      roundEndPage,
                      nextCommitPage + Math.ceil(Math.max(0, knownTotal - fetchedCount) / SKU_PAGE_SIZE) - 1,
                    )
                  : nextCommitPage - 1
                if (page > liveEnd || page > stopAtPage) break
                nextSchedule += 1
                if (!(await fetchOne(page))) break
              }
            } catch (err) {
              fail(err)
            } finally {
              done()
            }
          })()
        }
      })

      if (!isCurrent()) return null
    }
  } finally {
    buffer.clear()
  }

  if (!isCurrent()) return null
  const hasMore = !stoppedEarly
    && nextCommitPage > roundEndPage
    && (knownTotal === null || fetchedCount < knownTotal)

  return {
    items,
    total: knownTotal,
    loadedPages,
    fetchedCount,
    nextPage: nextCommitPage,
    hasMore,
  }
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
