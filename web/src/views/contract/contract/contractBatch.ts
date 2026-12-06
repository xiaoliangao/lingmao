import type { ContractRow } from '@/types/contract'

/** 合同列表批量作废与直接下载纯逻辑 */

/** 待签回、已签回的合同均可作废；已作废的不可再作废 */
export function canVoidContractRow(row: Pick<ContractRow, 'status'>): boolean {
  return row.status !== 'VOIDED'
}

/** 下载文件名优先使用后端返回的 fileName */
export function contractDownloadName(row: Pick<ContractRow, 'no' | 'fileName'>): string {
  return row.fileName?.trim() || `${row.no}.xlsx`
}
