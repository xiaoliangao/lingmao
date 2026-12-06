import { computed, type MaybeRefOrGetter, toValue } from 'vue'
import type { MatrixCell, MatrixColor } from '@/components/SkuMatrix.vue'
import type { CutQtyForm, ProductionItem } from '@/types/production'

/** 按加工数生成裁床数映射（纯函数，单测直接调用） */
export function buildCutQtysByOrderQty(items: readonly Pick<ProductionItem, 'id' | 'qty'>[]): Record<string, number> {
  const out: Record<string, number> = {}
  for (const it of items) {
    if (it.qty > 0) out[it.id] = it.qty
  }
  return out
}

/** 矩阵里是否已有填好的正数裁床数 */
export function hasCutQty(qtys: Record<string, number>): boolean {
  return Object.values(qtys).some((q) => q > 0)
}

/**
 * 裁床数的颜色 × 尺码表（RFC 013 §4，RFC 023 §21）：登记裁床数（ProdCutDialog）、报"裁剪"节点（ProdNodeDialogs）共用。
 * 格子 id 是生产单明细 id；上限 ⌊件数 × 1.05⌋，比已回良品少标红，都不拦输入，以后端为准。
 *
 *   const cut = useCutMatrix(() => doc.items)
 *   <SkuMatrix v-model="qtys" :sizes="doc.sizes" :colors="cut.colors.value" :skus="cut.cells.value" :max="cut.maxOf" :error="cut.tooFew" :sub="cut.sub" />
 *   cut.initial()            现在登记着的 { 明细 id: 裁床数 }
 *   cut.byOrderQty()         按加工数填 { 明细 id: 加工件数 }
 *   cut.changed(qtys)        改了的格子（0 和空一样 = 没登记），发给后端
 */
export function useCutMatrix(source: MaybeRefOrGetter<ProductionItem[]>) {
  const items = computed(() => toValue(source))
  const itemMap = computed(() => new Map(items.value.map((it) => [it.id, it])))

  const colors = computed<MatrixColor[]>(() => {
    const seen = new Map<string, MatrixColor>()
    for (const it of items.value) {
      if (!seen.has(it.colorId)) seen.set(it.colorId, { id: it.colorId, name: it.colorName, code: it.colorCode, hex: it.colorHex })
    }
    return [...seen.values()]
  })
  const cells = computed<MatrixCell[]>(() => items.value.map((it) => ({ id: it.id, colorId: it.colorId, sizeCode: it.sizeCode })))

  const maxOf = (id: string) => itemMap.value.get(id)?.maxCutQty
  const sub = (id: string) => {
    const it = itemMap.value.get(id)
    return it ? `件数 ${it.qty} · 已回良品 ${it.returnedQty - it.defectQty}` : null
  }
  const tooFew = (id: string, qty: number) => {
    const it = itemMap.value.get(id)
    return it && qty > 0 && qty < it.minCutQty ? `已经回了良品 ${it.returnedQty - it.defectQty} 件，最少填 ${it.minCutQty}` : null
  }

  const initial = (): Record<string, number> =>
    Object.fromEntries(items.value.filter((it) => it.cutQty != null).map((it) => [it.id, it.cutQty!]))
  const byOrderQty = (): Record<string, number> => buildCutQtysByOrderQty(items.value)
  const total = (qtys: Record<string, number>) => Object.values(qtys).reduce((s, q) => s + (q > 0 ? q : 0), 0)
  const changed = (qtys: Record<string, number>): CutQtyForm['items'] =>
    items.value
      .map((it) => ({ prdOrderItemId: it.id, cutQty: qtys[it.id]! > 0 ? qtys[it.id]! : null, was: it.cutQty ?? null }))
      .filter((r) => r.cutQty !== r.was)
      .map(({ prdOrderItemId, cutQty }) => ({ prdOrderItemId, cutQty }))

  return { colors, cells, maxOf, sub, tooFew, initial, byOrderQty, total, changed }
}
