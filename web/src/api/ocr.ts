import { http } from '@/utils/request'
import type { PageParams } from '@/api/system'
import type { PageResult } from '@/types/system'
import type { AiModelConfig, AiModelForm, OcrTaskRow } from '@/types/ocr'

/** 管理后台 › AI 功能 的模型服务（RFC 022 §7）：助手和对账单识别共用一个地址、一个 Key。只给超级管理员 */
export const aiModelApi = {
  config: () => http.get<AiModelConfig>('/api/admin/ai-model'),
  /** 不调模型；Key 空着是不改；两个模型名至少填一个。阿里云百炼 Coding Plan 的 Key 不让存（1000） */
  save: (form: AiModelForm) =>
    http.put<AiModelConfig>('/api/admin/ai-model', {
      baseUrl: form.baseUrl.trim(),
      apiKey: form.apiKey.trim() || null,
      assistantModel: form.assistantModel.trim() || null,
      visionModel: form.visionModel.trim() || null,
    }),
  /** 清掉：助手、对账单识别都用不了 */
  clear: () => http.delete<AiModelConfig>('/api/admin/ai-model'),
  /** 助手的模型问一句话、识别的模型认一张带 4 位数的图：都通了回一句话，有不通的报 1000 说原因。会用掉一点额度 */
  test: () => http.post<string>('/api/admin/ai-model/test', undefined, { timeout: 140_000 }),
  /** 最近的对账单识别 */
  ocrTasks: (params: PageParams) => http.get<PageResult<OcrTaskRow>>('/api/admin/ocr/tasks', params),
}
