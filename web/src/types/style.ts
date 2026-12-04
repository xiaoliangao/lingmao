// style 域（款式）的返回，和后端 module/style/dto 一一对应（RFC 005）。字段名、可能为 null 的地方都照后端写
import type { Attachment } from '@/types/biz'
import type { ColorOption, EnableStatus } from '@/types/basic'

export type StyleStatus = 'DRAFT' | 'ENABLED' | 'DISABLED'

/** 状态的叫法和标签颜色（StatusTag 的 tone） */
export const STYLE_STATUS: Record<StyleStatus, { label: string; tone: 'active' | 'pending' | 'off' }> = {
  DRAFT: { label: '草稿', tone: 'pending' },
  ENABLED: { label: '启用', tone: 'active' },
  DISABLED: { label: '停用', tone: 'off' },
}

/** 资料包状态：资料包生效、作废时回写。NONE 还没有生效的生产 BOM（只有草稿也算），PROD 有 */
export type TechPackStatus = 'NONE' | 'PROD'

export const TECH_PACK_STATUS: Record<TechPackStatus, { label: string; tone: 'off' | 'progress' | 'done' }> = {
  NONE: { label: '无', tone: 'off' },
  PROD: { label: '已生效', tone: 'done' },
}

/** 详情页的按钮（StyleDetailVO.actions） */
export type StyleAction = 'enable' | 'disable' | 'edit' | 'remove'

/** 列表的一行 */
export interface StyleRow {
  id: string
  code: string
  name: string
  aliasName: string | null
  /** 字典 style_class，款号开头两位 */
  styleClass: string
  /** 品类线（字典 product_line）：建款时按大类定，不变（RFC 013 §2） */
  productLine: string
  /** 字典 brand 的 value */
  brand: string
  categoryId: string
  categoryName: string
  year: number
  season: string
  wave: string | null
  designerId: string | null
  designerName: string | null
  sizeGroupId: string
  sizeGroupName: string
  sizeCount: number
  colorCount: number
  skuCount: number
  /** 启用 SKU 里最低的吊牌价（RFC 023 §14）；都没填是 null */
  tagPrice: number | null
  /** 最高的吊牌价；和 tagPrice 不一样时显示范围 */
  tagPriceMax: number | null
  status: StyleStatus
  techPackStatus: TechPackStatus
  updateTime: string
  /** 主图，没有是 null */
  image: Attachment | null
  /** 款式上启用的颜色，按顺序 */
  colors: ColorOption[]
}

/** 款式上的一个颜色。status 是在这个款上停没停用，colorStatus 是基础资料里的颜色停没停用；skuCount > 0 的只能停用 */
export interface StyleColor {
  colorId: string
  code: string
  name: string
  hex: string | null
  seq: number
  status: EnableStatus
  colorStatus: EnableStatus
  skuCount: number
  /** 这个颜色的图（RFC 023 §12）：同一颜色的 SKU 都用它；导入的老款可能没有 */
  image: Attachment | null
}

/** SKU 上的 7 种价格（RFC 023 §14），元/件，都选填。只存、只显示，不参与计算；成本价没有"看成本"权限时是 null */
export interface SkuPrices {
  tagPrice: number | null
  listPrice: number | null
  costPrice: number | null
  agentPrice: number | null
  barePrice: number | null
  baseSalePrice: number | null
  guidePrice: number | null
}

export type SkuPriceKey = keyof SkuPrices

/** 显示顺序和叫法；cost = 只给有"看成本"的人 */
export const SKU_PRICES: { key: SkuPriceKey; label: string; cost?: boolean }[] = [
  { key: 'tagPrice', label: '吊牌价' },
  { key: 'listPrice', label: '标价' },
  { key: 'costPrice', label: '成本价', cost: true },
  { key: 'agentPrice', label: '代理价' },
  { key: 'barePrice', label: '裸价' },
  { key: 'baseSalePrice', label: '基础售价' },
  { key: 'guidePrice', label: '指导价' },
]

export interface StyleSku extends SkuPrices {
  id: string
  /** 款号-颜色编码-尺码 */
  code: string
  colorId: string
  colorCode: string
  colorName: string
  colorHex: string | null
  sizeCode: string
  barcode: string | null
  status: EnableStatus
}

export interface StyleDetail {
  id: string
  code: string
  name: string
  aliasName: string | null
  styleClass: string
  /** 品类线（字典 product_line）：建款时按大类定，不变（RFC 013 §2） */
  productLine: string
  brand: string
  categoryId: string
  categoryName: string
  /** 女装/上衣/衬衫 */
  categoryPath: string
  year: number
  season: string
  wave: string | null
  styleTag: string | null
  series: string | null
  gender: string | null
  designerId: string | null
  designerName: string | null
  patternMakerId: string | null
  patternMakerName: string | null
  source: string
  customerId: string | null
  customerStyleNo: string | null
  sampleNo: string | null
  sizeGroupId: string
  sizeGroupName: string
  sizes: string[]
  composition: string | null
  execStandard: string | null
  safetyCategory: string | null
  /** 启用 SKU 里最低的吊牌价（RFC 023 §14） */
  tagPrice: number | null
  tagPriceMax: number | null
  defaultFactoryId: string | null
  defaultFactoryCode: string | null
  /** 简称 */
  defaultFactoryName: string | null
  /** yyyy-MM-dd */
  launchDate: string | null
  status: StyleStatus
  techPackStatus: TechPackStatus
  remark: string | null
  /** 领猫导入带过来的附加属性（等级、版型库单号……），只看 */
  legacyAttrs: Record<string, string> | null
  createBy: string | null
  createByName: string | null
  createTime: string
  updateTime: string
  colors: StyleColor[]
  skuCount: number
  /** 主图：排在最前、启用、有图的颜色的图；一个都没有用"其他图片"的第一张（RFC 023 §12） */
  image: Attachment | null
  /** 启用的颜色里还没有图的个数 */
  missingColorImages: number
  /** 其他图片（背面、细节图）；不是主图 */
  images: Attachment[]
  actions: StyleAction[]
}

/** 选款式的弹窗（DataPick kind="style"）的一行：启用的款式 */
export interface StylePickRow {
  id: string
  code: string
  name: string
  /** 只列启用的；带 includeDraft 时也有草稿 */
  status: StyleStatus
  aliasName: string | null
  /** 品类线：一张订单只能放一条线的款 */
  productLine: string
  brand: string
  categoryId: string
  categoryName: string
  year: number
  season: string
  tagPrice: number | null
  techPackStatus: TechPackStatus
  image: Attachment | null
  colors: ColorOption[]
}

export interface StyleCreateResult {
  id: string
  code: string
  skuCount: number
}
