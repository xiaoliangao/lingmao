import type { QcForm, QcPendingRow, QcSource } from '@/types/quality'

/**
 * 质检待检「批量合格」纯逻辑（哪些行能勾、按单条验货框同口径构造记录）：
 * 保持纯 TypeScript、不依赖 Vue / Element Plus，node --test 直接运行。
 */

/** 复检（attemptNo > 1）的行不能走批量合格，须点单行「验货」逐项核查 */
export function canBatchPassQcRow(row: Pick<QcPendingRow, 'attemptNo'>): boolean {
  return row.attemptNo <= 1
}

/**
 * 构造批量合格的单条提交载荷（与 QcInspectDialog.vue 一致）：
 * - 抽检数取来源单 AQL 2.5 建议抽检数（aqlSample）；无建议抽检数时返回 null（调用方报错跳过、保留勾选）
 * - 不合格数 0、结论 PASS、问题类型与照片均空、不扣款
 */
export function buildBatchPassQcForm(
  source: Pick<QcSource, 'kind' | 'sourceId' | 'aqlSample'>,
  inspectDate: string,
): QcForm | null {
  if (source.aqlSample == null || source.aqlSample <= 0) return null
  return {
    kind: source.kind,
    sourceId: source.sourceId,
    inspectDate,
    sampleQty: source.aqlSample,
    defectQty: 0,
    result: 'PASS',
    defectTypes: [],
    note: null,
    photos: [],
    deductAmount: null,
  }
}
