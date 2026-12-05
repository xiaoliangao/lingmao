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
  /** 显示用：样衣上自己的叫法，没有就是基础资料的名字（RFC 023 §11） */
  name: string
  /** 样衣上自己的叫法；null = 跟着基础资料 */
  customName: string | null
  /** 基础资料里的名字 */
  baseName: string
  hex: string | null
  /** 颜色档案：1 启用 0 停用 */
  status: number
}

/** 某个样衣给基础颜色起过的名字（RFC 024 §9）：选颜色时按它也能搜到这个颜色 */
export interface SampleColorAlias {
  colorId: string
  name: string
}

/** 样衣表单上的一个颜色：name 空 = 跟着基础资料，填了 = 只在这个样衣上这么叫，不改基础资料 */
export interface SampleColorForm {
  colorId: string
  name: string | null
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
  sampleDate: string | null
  remark: string
  colors: SampleColorForm[]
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
  /** 颜色：name 是基础资料的名字（款式用它），sampleName 是样衣上改过的叫法（RFC 023 §11，只做提示） */
  colors: { colorId: string; code: string; name: string; hex: string | null; sampleName: string | null }[]
  images: Attachment[]
}
