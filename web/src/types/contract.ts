import type { Attachment, DocLog, StatusTone } from '@/types/biz'

/**
 * 合同（docs/api/11-合同.md，RFC 020，PRD §6.11）：甲方自己的 Excel 模板，占位符写成 {{乙方}}；
 * 采购单、外发加工单、成品采购单审核后生成，下载 Excel 线下签，签回件传回来归档
 */

/** 模板适用哪种单据 */
export type ContractKind = 'PURCHASE' | 'PRODUCTION'

export const CONTRACT_KIND: Record<ContractKind, string> = {
  PURCHASE: '采购合同',
  PRODUCTION: '加工合同',
}

/** 合同从哪种单据生成 */
export type ContractSource = 'PURCHASE_ORDER' | 'PRODUCTION_ORDER'

export const CONTRACT_SOURCE: Record<ContractSource, { label: string; kind: ContractKind }> = {
  PURCHASE_ORDER: { label: '采购合同', kind: 'PURCHASE' },
  PRODUCTION_ORDER: { label: '加工合同', kind: 'PRODUCTION' },
}

export type ContractStatus = 'WAIT_SIGN' | 'SIGNED' | 'VOIDED'

export const CONTRACT_STATUS: Record<ContractStatus, { label: string; tone: StatusTone }> = {
  WAIT_SIGN: { label: '待签回', tone: 'pending' },
  SIGNED: { label: '已签回', tone: 'done' },
  VOIDED: { label: '已作废', tone: 'void' },
}

/** 操作记录里的动作 */
export const CONTRACT_LOG_ACTION: Record<string, string> = {
  create: '生成',
  sign: '签回',
  void: '作废',
}

/** 模板里能写的一个占位符 */
export interface Placeholder {
  name: string
  group: string
  note: string
  /** 只有这种合同能用；null = 两种都能用 */
  only: ContractKind | null
}

/** 模板列表的一行：模板 + 在用的那一版 */
export interface TemplateRow {
  id: string
  kind: ContractKind
  name: string
  /** 1 启用 0 停用 */
  status: number
  remark: string | null
  versionId: string | null
  versionNo: number | null
  fileName: string | null
  /** 带签名 */
  fileUrl: string | null
  placeholders: string[] | null
  uploadBy: string | null
  uploadByName: string | null
  uploadTime: string | null
  /** 所有版本一共出过几份合同 */
  usedCount: number
}

export interface TemplateVersion {
  id: string
  versionNo: number
  fileName: string
  fileUrl: string
  placeholders: string[]
  /** 1 在用 0 停用（有了新版本） */
  status: number
  remark: string | null
  createBy: string | null
  createByName: string | null
  createTime: string
  usedCount: number
}

export interface TemplateUploaded {
  id: string
  versionNo: number
}

export interface ContractQuery {
  keyword?: string
  status?: ContractStatus[]
  sourceType?: ContractSource
  supplierId?: string | null
  /** 签订日期 ≥ */
  dateFrom?: string
  dateTo?: string
  mine?: boolean
}

export interface ContractRow {
  id: string
  no: string
  sourceType: ContractSource
  sourceId: string
  sourceNo: string
  supplierId: string
  supplierName: string
  companyId: string
  companyName: string
  templateId: string
  templateName: string
  templateVersionNo: number
  signDate: string
  /** 没有对应价格权限的是 null */
  amount: string | null
  status: ContractStatus
  /** 乐观锁版本，签回 / 批量作废时传 */
  version: number
  /** 生成的 Excel，带签名；没有合同文件或无对应价格权限时为 null */
  fileUrl: string | null
  /** 合同文件名，和详情一致；没有合同文件或无对应价格权限时为 null */
  fileName: string | null
  signedDate: string | null
  createBy: string | null
  createByName: string | null
  createTime: string
}

/** {{明细}} 展开的表 */
export interface ContractTable {
  headers: string[]
  /** 每列的数字格式；null = 文字列 */
  formats: (string | null)[]
  rows: string[][]
  total: string[]
}

export interface ContractDetail extends ContractRow {
  /** 模板用到的占位符 → 值（按模板里的顺序）；乙方账号没有银行权限的遮住 */
  values: Record<string, string>
  detail: ContractTable | null
  /** 留空待手填的占位符 */
  missing: string[]
  fileUrl: string
  fileName: string
  signedFiles: Attachment[]
  signedBy: string | null
  signedByName: string | null
  voidReason: string | null
  voidBy: string | null
  voidByName: string | null
  voidTime: string | null
  /** sign 上传签回件、void 作废 */
  actions: ('sign' | 'void')[]
  logs: DocLog[]
}

export interface ContractPreviewReq {
  sourceType: ContractSource
  sourceId: string
  templateId: string
  signDate?: string
}

export interface ContractPreview {
  templateId: string
  templateName: string
  templateVersionNo: number
  amount: string
  values: Record<string, string>
  detail: ContractTable | null
  missing: string[]
  /** 不能生成的原因；不空就不能生成 */
  problems: string[]
}

export interface ContractCreated {
  id: string
  no: string
}
