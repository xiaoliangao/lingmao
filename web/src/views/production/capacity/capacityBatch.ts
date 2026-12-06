import type { CapacityForm, CapacityRow } from '@/types/production'

/** 工厂产能批量「沿用上月」纯逻辑 */

/** 本月尚未重新登记的（沿用更早月份记录）才可点沿用上月 */
export function canCarryForwardCapacity(row: Pick<CapacityRow, 'startMonth'>, targetMonth: string): boolean {
  return row.startMonth !== targetMonth
}

/** 按当前生效的日产能和备注登记到目标月份 */
export function buildCarryForwardCapacityForm(
  row: Pick<CapacityRow, 'factoryId' | 'categoryId' | 'dailyQty' | 'remark'>,
  targetMonth: string,
): CapacityForm {
  return {
    factoryId: row.factoryId,
    categoryId: row.categoryId,
    month: targetMonth,
    dailyQty: row.dailyQty,
    remark: row.remark ?? null,
  }
}
