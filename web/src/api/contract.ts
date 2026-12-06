import { http, snapshotRequestBody, upload, type RequestOptions } from '@/utils/request'
import type { PageResult, FileVO } from '@/types/system'
import type { DocActionReq } from '@/types/biz'
import type { ExcelBook } from '@/types/techpack'
import type {
  ContractCreated, ContractDetail, ContractKind, ContractPreview, ContractPreviewReq, ContractQuery, ContractRow, ContractSource,
  Placeholder, TemplateRow, TemplateUploaded, TemplateVersion,
} from '@/types/contract'
import type { PageParams } from './system'

/** 合同（docs/api/11-合同.md，RFC 020） */

const base = '/api/contracts'
const tplBase = '/api/contract-templates'

export const contractApi = {
  /** 要 contract:contract:list；没有对应价格权限的金额是 null */
  page: (params: PageParams & ContractQuery) => http.get<PageResult<ContractRow>>(base, params),
  /** 一张采购单 / 生产单的合同（作废的也列） */
  ofSource: (sourceType: ContractSource, sourceId: string) => http.get<ContractRow[]>(`${base}/of-source`, { sourceType, sourceId }),
  get: (id: string) => http.get<ContractDetail>(`${base}/${id}`),
  /** 生成的 Excel 读成表格数据 */
  excel: (id: string) => http.get<ExcelBook>(`${base}/${id}/excel`),
  /** 生成前预览：problems 不空就不能生成 */
  preview: (body: ContractPreviewReq, options?: RequestOptions) => http.post<ContractPreview>(`${base}/preview`, snapshotRequestBody(body), options),
  create: (body: ContractPreviewReq) => http.post<ContractCreated>(base, snapshotRequestBody(body)),
  /** 上传签回件（整组替换）：待签回 → 已签回；返回新的 version */
  sign: (id: string, body: { version: number; files: FileVO[]; signedDate?: string }) =>
    http.put<number>(`${base}/${id}/signed`, snapshotRequestBody(body)),
  /** 作废，reason 必填 */
  void: (id: string, body: DocActionReq, options?: RequestOptions) =>
    http.post<void>(`${base}/${id}/void`, snapshotRequestBody(body), options),
}

export const contractTemplateApi = {
  list: (params?: { kind?: ContractKind; enabledOnly?: boolean }) => http.get<TemplateRow[]>(tplBase, params),
  placeholders: () => http.get<Placeholder[]>(`${tplBase}/placeholders`),
  versions: (id: string) => http.get<TemplateVersion[]>(`${tplBase}/${id}/versions`),
  excel: (versionId: string) => http.get<ExcelBook>(`${tplBase}/versions/${versionId}/excel`),
  /** 导入：有不认识的占位符报 1000（data 是那几个） */
  create: (file: File, fields: { kind: ContractKind; name: string; remark?: string }) =>
    upload<TemplateUploaded>(tplBase, file, { fields: { kind: fields.kind, name: fields.name, ...(fields.remark ? { remark: fields.remark } : {}) } }),
  /** 更新：出新版本，旧版本停用 */
  newVersion: (id: string, file: File, remark?: string) =>
    upload<TemplateUploaded>(`${tplBase}/${id}/versions`, file, { fields: remark ? { remark } : {} }),
  enable: (id: string) => http.post<void>(`${tplBase}/${id}/enable`),
  disable: (id: string) => http.post<void>(`${tplBase}/${id}/disable`),
  /** 出过合同的报 1005 */
  remove: (id: string) => http.delete<void>(`${tplBase}/${id}`),
}
