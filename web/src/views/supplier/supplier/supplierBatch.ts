import type { SupplierRow } from '@/types/supplier'

/** 供应商列表批量动作前置校验纯逻辑（不依赖 Vue / Element Plus） */

export function canSubmitSupplier(row: Pick<SupplierRow, 'status'>): boolean {
  return row.status === 'PENDING_ADMIT'
}

export function canAuditSupplier(row: Pick<SupplierRow, 'status'>): boolean {
  return row.status === 'ADMITTING'
}

/** 照后端 SupplierRules.UNDELETABLE：准入审批中和黑名单不能删除 */
export function canDeleteSupplier(row: Pick<SupplierRow, 'status'>): boolean {
  return row.status !== 'ADMITTING' && row.status !== 'BLACKLISTED'
}
