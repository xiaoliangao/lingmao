import type { CompareRow, DeductionRow, StatementAction, StatementItem, StatementRow } from '@/types/settle'

/**
 * 对账与扣款相关纯逻辑（明细搜索/缺单价筛选、比对差异勾选判断、对账单批量动作判断、扣款可删判断）：
 * 不依赖 Vue / Element Plus，供单测直接运行。
 */

export function isMissingStatementPrice(item: Pick<StatementItem, 'sourceType' | 'price'>): boolean {
  return item.sourceType !== 'DEDUCTION' && item.price == null
}

/** 对账单明细搜索 + "只看缺单价"筛选 */
export function filterStatementItems<
  T extends Pick<StatementItem, 'sourceType' | 'price' | 'sourceNo' | 'deliveryNo' | 'orderNo' | 'description'>,
>(
  items: readonly T[],
  filter: { keyword: string; onlyMissingPrice: boolean },
): T[] {
  const base = filter.onlyMissingPrice ? items.filter(isMissingStatementPrice) : items
  const words = filter.keyword.trim().toUpperCase().split(/[\s,，、]+/).filter(Boolean)
  if (!words.length) return [...base]
  return base.filter((it) => {
    const hay = [it.sourceNo ?? '', it.deliveryNo ?? '', it.orderNo ?? '', it.description ?? ''].map((s) => s.toUpperCase())
    return words.every((w) => hay.some((s) => s.includes(w)))
  })
}

/** 比对差异表仅不一致的行需要填说明 */
export function canEditCompareNote(row: Pick<CompareRow, 'outcome'>): boolean {
  return row.outcome !== 'MATCH'
}

/** 扣款列表可勾选删除：未进对账单且非质检记录来源 */
export function canDeleteDeduction(row: Pick<DeductionRow, 'sourceType' | 'statementId'>): boolean {
  return row.sourceType !== 'QC_INSPECTION' && !row.statementId
}

/**
 * 对账单列表行能否做发送 / 撤回 / 作废：
 * 行上带了 actions 优先按 actions；后端 StatementRowVO 未带 actions 时照 StatementServiceImpl.FLOW 口径推导。
 */
export function canStatementRowAction(
  row: Pick<StatementRow, 'status' | 'itemCount'> & { actions?: readonly StatementAction[] },
  action: 'send' | 'withdraw' | 'void',
): boolean {
  if (Array.isArray(row.actions)) return row.actions.includes(action)
  if (action === 'send') return row.status === 'DRAFT' && row.itemCount > 0
  if (action === 'withdraw') return row.status === 'SENT'
  return row.status === 'DRAFT'
}
