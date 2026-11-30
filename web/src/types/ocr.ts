// 识别服务（RFC 022，docs/api/09-对账.md §5），和后端 module/system/dto/OcrConfig*、module/settle/dto/Ocr* 一一对应

/** GET /api/admin/ocr：看图模型的参数，Key 只回后 4 位 */
export interface OcrConfig {
  /** 地址、Key、模型名都有、Key 解得开：对账单上能识别照片、PDF */
  configured: boolean
  baseUrl: string | null
  model: string | null
  /** 如 ****abcd */
  keyHint: string | null
  /** 存的 Key 解不开（换了服务器或 JWT_SECRET），要重填 */
  secretUnreadable: boolean
  updateTime: string | null
  updateByName: string | null
}

/** PUT /api/admin/ocr */
export interface OcrConfigForm {
  baseUrl: string
  /** 空着是不改 */
  apiKey: string
  model: string
}

export type OcrTaskStatus = 'DONE' | 'FAILED' | 'COMPARED'

export const OCR_TASK_STATUS: Record<OcrTaskStatus, { label: string; tone: 'pending' | 'done' | 'danger' }> = {
  DONE: { label: '识别完没比对', tone: 'pending' },
  COMPARED: { label: '已比对', tone: 'done' },
  FAILED: { label: '失败', tone: 'danger' },
}

/** GET /api/admin/ocr/tasks 的一行 */
export interface OcrTaskRow {
  id: string
  statementId: string
  statementNo: string
  partnerName: string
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
