import type { Attachment, DocLog, StatusTone } from '@/types/biz'
import type { FileVO } from '@/types/system'

/**
 * 样衣（研发打样精简版，docs/api/12-研发打样.md，RFC 021，PRD §6.3）：样衣档案 + 转成款式。
 * 打样单、节点、评审等甲方面谈（Q26）以后再做
 */

export type SampleStatus = 'DEVELOPING' | 'CONVERTED' | 'ELIMINATED'

export const SAMPLE_STATUS: Record<SampleStatus, { label: string; tone: StatusTone }> = {
  DEVELOPING: { label: '开发中', tone: 'progress' },
  CONVERTED: { label: '已转款', tone: 'done' },
  ELIMINATED: { label: '已淘汰', tone: 'off' },
}

/** 操作记录里的动作 */
export const SAMPLE_LOG_ACTION: Record<string, string> = {
  create: '新建',
  edit: '修改',
  images: '换图',
  convert: '转成款式',
  eliminate: '淘汰',
  restore: '恢复',
}

/** 详情的 actions */
export type SampleAction = 'edit' | 'convert' | 'eliminate' | 'restore' | 'delete'

export interface SampleQuery {
  status?: SampleStatus[]
  categoryId?: string
  year?: number
  season?: string
  designerId?: string
  /** 样衣编号、名称、面料说明、转出的款号 */
  keyword?: string
  /** 只看我建的、我是设计师的 */
  mine?: boolean
}

export interface SampleRow {
  id: string
  code: string
  name: string
  image: Attachment | null
  brand: string
  categoryId: string
  categoryName: string
  year: number
  season: string
  wave: string | null
  designerId: string | null
  designerName: string | null
  patternMakerId: string | null
  patternMakerName: string | null
  source: string
  sizeGroupId: string | null
  sizeGroupName: string | null
  sampleFactoryId: string | null
  sampleFactoryName: string | null
  fabricDesc: string | null
  /** yyyy-MM-dd */
  sampleDate: string | null
  status: SampleStatus
  eliminateReason: string | null
  remark: string | null
  version: number
  /** 转出了几个款 */
  styleCount: number
  createBy: string | null
  createByName: string | null
  createTime: string
}

export interface SampleColor {
  colorId: string
  code: string
  name: string
  /** 颜色档案：1 启用 0 停用 */
  status: number
}

export interface SampleStyle {
  styleId: string
  code: string
  name: string
  status: 'DRAFT' | 'ENABLED' | 'DISABLED'
  createByName: string | null
  createTime: string
}

export interface SampleDetail extends SampleRow {
  colors: SampleColor[]
  images: Attachment[]
  styles: SampleStyle[]
  actions: SampleAction[]
  logs: DocLog[]
}

/** 新建、修改（整体覆盖） */
export interface SampleForm {
  name: string
  brand: string
  categoryId: string | null
  year: number | null
  season: string
  wave: string | null
  designerId: string | null
  patternMakerId: string | null
  source: string
  sizeGroupId: string | null
  sampleFactoryId: string | null
  fabricDesc: string
  sampleDate: string | null
  remark: string
  colorIds: string[]
  /** 只在新建时用 */
  images: FileVO[]
  /** 修改时带上 */
  version?: number
}

/** 转成款式时"新建款式"表单的预填：停用的品类、尺码组是 null，停用的颜色不带 */
export interface SampleStyleDraft {
  sampleCode: string
  name: string
  brand: string
  categoryId: string | null
  categoryName: string | null
  year: number
  season: string
  wave: string | null
  designerId: string | null
  designerName: string | null
  patternMakerId: string | null
  patternMakerName: string | null
  source: string
  sizeGroupId: string | null
  defaultFactoryId: string | null
  defaultFactoryName: string | null
  remark: string
  colorIds: string[]
  images: Attachment[]
}
