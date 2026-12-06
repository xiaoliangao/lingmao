import type { MatrixCell, MatrixColor } from '@/components/SkuMatrix.vue'
import type { FgStyleOption } from '@/types/fg'

/**
 * 成品单据画矩阵（docs/api/07 §3.2）：格子 id 就是款式 SKU id。
 * 停用的颜色、SKU 也能录（老款期初、退回的货），所以格子不带 status、不灰掉。
 *
 *   const cells = fgCells(style, (id) => onOrder.has(id))      只留订单上的、回货单上的那几格
 *   <SkuMatrix :sizes="style.sizes" :colors="fgColors(style, cells)" :skus="cells" … />
 */
export function fgCells(style: FgStyleOption, keep?: (skuId: string) => boolean): MatrixCell[] {
  return style.skus.filter((k) => !keep || keep(k.id)).map((k) => ({ id: k.id, colorId: k.colorId, sizeCode: k.sizeCode }))
}

/** 有格子的颜色才占一行 */
export function fgColors(style: FgStyleOption, cells: MatrixCell[]): MatrixColor[] {
  const used = new Set(cells.map((c) => c.colorId))
  return style.colors.filter((c) => used.has(c.id))
}

/** 有格子的尺码才占一列，按款式尺码组的顺序 */
export function fgSizes(style: FgStyleOption, cells: MatrixCell[]): string[] {
  const used = new Set(cells.map((c) => c.sizeCode))
  return style.sizes.filter((s) => used.has(s))
}

/** 发货出库单格可发数：按订单 100% 未发数和现库存取小（不按 103% 超发），且不超过后端上限 */
export function shippableQty(line: { orderQty: number; shippedQty: number; maxQty: number; stockQty: number }): number {
  const remain = Math.max(0, line.orderQty - line.shippedQty)
  return Math.max(0, Math.min(remain, line.maxQty, Math.max(0, line.stockQty)))
}

/** 按格子列表生成填数映射（> 0 的保留，0 留空与 SkuMatrix 约定一致） */
export function buildFillQtys(ids: readonly string[], valueOf: (id: string) => number): Record<string, number> {
  const out: Record<string, number> = {}
  for (const id of ids) {
    const v = Math.floor(valueOf(id))
    if (v > 0) out[id] = v
  }
  return out
}

/** 是否已有至少一格填了正数 */
export function hasPositiveQty(maps: readonly Record<string, number>[]): boolean {
  return maps.some((m) => Object.values(m).some((q) => q > 0))
}
