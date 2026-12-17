import { computed, ref, toValue, watch, type MaybeRefOrGetter, type WatchSource } from 'vue'

export interface LocalPageSlice<T> {
  items: T[]
  page: number
  size: number
  total: number
  totalPages: number
}

/** 计算合法的每页条数与页码（1..totalPages） */
export function clampPage(page: number, total: number, size: number): { page: number; size: number; totalPages: number } {
  const safeSize = Number.isFinite(size) && size >= 1 ? Math.floor(size) : 1
  const safeTotal = Number.isFinite(total) && total >= 0 ? Math.floor(total) : 0
  const totalPages = Math.max(1, Math.ceil(safeTotal / safeSize))
  const rawPage = Number.isFinite(page) ? Math.floor(page) : 1
  return {
    page: Math.min(Math.max(1, rawPage), totalPages),
    size: safeSize,
    totalPages,
  }
}

/** 对本地数组切片；页码越界时自动夹到 [1, totalPages]，不返回空越界页 */
export function sliceLocalPage<T>(rows: readonly T[], page: number, size: number): LocalPageSlice<T> {
  const { page: safePage, size: safeSize, totalPages } = clampPage(page, rows.length, size)
  const start = (safePage - 1) * safeSize
  return {
    items: rows.slice(start, start + safeSize),
    page: safePage,
    size: safeSize,
    total: rows.length,
    totalPages,
  }
}

export interface UseLocalPaginationOptions {
  /** 可选每页条数；默认取第一项作为初始条数和显示分页的阈值 */
  pageSizes: readonly number[]
  /** 初始每页条数，默认 pageSizes[0] */
  initialSize?: number
  /** 任一筛选条件变化时回到第 1 页 */
  resetOn?: WatchSource<unknown>[]
}

/**
 * 本地数组翻页：只把当前页切片交给 el-table，避免一次性渲染成千上万行。
 * - 条数不超过 pageSizes[0] 时 showPagination 为 false，保持小列表与无分页时一致
 * - resetOn 中的筛选条件变化时自动回到第 1 页
 * - 条数变少或切换更大每页条数导致当前页超出总页数时自动退到最后一页
 */
export function useLocalPagination<T>(
  source: MaybeRefOrGetter<readonly T[]>,
  options: UseLocalPaginationOptions,
) {
  const pageSizes = [...options.pageSizes]
  const minSize = pageSizes[0] ?? 1
  const page = ref(1)
  const size = ref(options.initialSize ?? minSize)

  const total = computed(() => toValue(source).length)
  const totalPages = computed(() => clampPage(page.value, total.value, size.value).totalPages)
  const showPagination = computed(() => total.value > minSize)
  const items = computed<T[]>(() => sliceLocalPage(toValue(source), page.value, size.value).items)

  if (options.resetOn?.length) {
    watch(options.resetOn, () => {
      page.value = 1
    })
  }

  watch(totalPages, (max) => {
    if (page.value > max) page.value = max
  })

  return { page, size, pageSizes, total, totalPages, showPagination, items }
}
