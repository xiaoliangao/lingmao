// AI 功能的模型服务、对账单识别（RFC 022 §4、§7，docs/api/09-对账.md §5），和后端 module/system/dto/AiModel*、module/settle/dto/Ocr* 一一对应

/** GET /api/admin/ai-model：AI 功能用的模型服务（RFC 022 §7），助手和对账单识别共用地址、Key，Key 只回后 4 位 */
export interface AiModelConfig {
  /** 地址、Key、助手的模型都有、Key 解得开（还要开着 AI 功能助手才能用） */
  assistantReady: boolean
  /** 地址、Key、识别的模型都有、Key 解得开（还要开着 AI 功能对账单上才能识别） */
  visionReady: boolean
  baseUrl: string | null
  /** 助手用的模型（问答、替人查系统） */
  assistantModel: string | null
  /** 对账单识别用的模型（要能看图） */
  visionModel: string | null
  /** 数据去哪：external 外部的模型服务 / self-hosted 内网自己部署的（按地址判断）；没填地址是 null */
  mode: 'external' | 'self-hosted' | null
  /** 如 ****abcd */
  keyHint: string | null
  /** 存的 Key 解不开（换了服务器或 JWT_SECRET），要重填 */
  secretUnreadable: boolean
  updateTime: string | null
  updateByName: string | null
}

/** PUT /api/admin/ai-model：两个模型名至少填一个 */
export interface AiModelForm {
  baseUrl: string
  /** 空着是不改 */
  apiKey: string
  assistantModel: string
  visionModel: string
}

export type OcrTaskStatus = 'DONE' | 'FAILED' | 'COMPARED'

export const OCR_TASK_STATUS: Record<OcrTaskStatus, { label: string; tone: 'pending' | 'done' | 'danger' }> = {
  DONE: { label: '识别完没比对', tone: 'pending' },
  COMPARED: { label: '已比对', tone: 'done' },
  FAILED: { label: '失败', tone: 'danger' },
}

/** BOM 表的识别"比对"了就是拿去导入了（RFC 023 §3） */
export function ocrStatusLabel(row: Pick<OcrTaskRow, 'kind' | 'status'>): string {
  if (row.kind === 'BOM' && row.status === 'DONE') return '识别完没导入'
  if (row.kind === 'BOM' && row.status === 'COMPARED') return '已导入'
  return OCR_TASK_STATUS[row.status]?.label ?? row.status
}

/** GET /api/admin/ocr/tasks 的一行：对账单、BOM 表的识别一起列，新的在前 */
export interface OcrTaskRow {
  id: string
  /** STATEMENT 对账单 / BOM 资料包的 BOM 表 */
  kind: 'STATEMENT' | 'BOM'
  /** 对账单的才有，BOM 的是 null */
  statementId: string | null
  statementNo: string | null
  partnerName: string | null
  /** BOM 的才有，对账单的是 null */
  styleId: string | null
  styleCode: string | null
  techPackId: string | null
  pages: number
  model: string
  status: OcrTaskStatus
  error: string | null
  /** 人改了几个格子（比对了才有） */
  editedCells: number | null
  inputTokens: number | null
  outputTokens: number | null
  durationMs: number | null
  createByName: string | null
  createTime: string
}

/** 交给识别的原件 */
export interface OcrFile {
  url: string
  name: string
  size: number | null
}

/** POST /api/statements/{id}/recognize 返回：认出的表给人核对 */
export interface OcrTask {
  id: string
  files: OcrFile[]
  pages: number
  model: string
  /** 第一行一般是表头，格子是原文 */
  rows: string[][]
  /** 模型拿不准的地方 */
  unclear: string[]
  inputTokens: number
  outputTokens: number
  durationMs: number
}
