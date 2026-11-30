import { http } from '@/utils/request'
import type { PageParams } from '@/api/system'
import type { PageResult } from '@/types/system'
import type { OcrConfig, OcrConfigForm, OcrTaskRow } from '@/types/ocr'

/** 管理后台 › 识别服务（RFC 022 §2）：只给超级管理员 */
export const ocrApi = {
  config: () => http.get<OcrConfig>('/api/admin/ocr'),
  /** 不调模型；Key 空着是不改。阿里云百炼 Coding Plan 的 Key 不让存（1000） */
  save: (form: OcrConfigForm) =>
    http.put<OcrConfig>('/api/admin/ocr', { baseUrl: form.baseUrl.trim(), apiKey: form.apiKey.trim() || null, model: form.model.trim() }),
  clear: () => http.delete<OcrConfig>('/api/admin/ocr'),
  /** 画一张带 4 位数的图让模型认：通了回一句话，不通报 1000 说原因。会用掉一点额度 */
  test: () => http.post<string>('/api/admin/ocr/test', undefined, { timeout: 70_000 }),
  tasks: (params: PageParams) => http.get<PageResult<OcrTaskRow>>('/api/admin/ocr/tasks', params),
}
