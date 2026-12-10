// techpack 域（资料包、核价、BOM 表导入、工艺单预览）的返回，和后端 module/techpack/dto 对应（docs/api/01-资料包.md）。
// 字段名照数据库设计 §9 的列名转 camelCase；可能为 null 的地方都写了。用量、单价、金额是后端的 BigDecimal，到前端是 JSON 数字
import type { Attachment, StatusTone } from '@/types/biz'
import type { ColorOption, EnableStatus, MaterialSource } from '@/types/basic'
import type { FileVO } from '@/types/system'

// ---------------------------------------------------------------- 枚举和叫法

/**
 * 阶段（tp_tech_pack.stage）：一期只有生产 BOM，发工厂、算料，需求订单锁它（PRD §6.4.1）。
 * 研发不填物料清单（甲方 11-18 答 Q24），二期生产单自己的资料包才有别的阶段；页面上不显示阶段
 */
export type PackStage = 'PROD'

/** 版本的叫法："V2" */
export function packName(p: { version: number }): string {
  return 'V' + p.version
}

/** 版本状态：草稿能改；生效后只读，要改点"修订"；新版本生效时，旧的自动变已作废（还能看） */
export type PackStatus = 'DRAFT' | 'EFFECTIVE' | 'VOIDED'

export const PACK_STATUS: Record<PackStatus, { label: string; tone: StatusTone }> = {
  DRAFT: { label: '草稿', tone: 'off' },
  EFFECTIVE: { label: '已生效', tone: 'done' },
  VOIDED: { label: '已作废', tone: 'void' },
}

/**
 * 资料包详情的按钮（后端按"状态 ∩ 权限 ∩ 业务条件"算好）：
 * edit 改草稿（含传工艺单、从 BOM 表导入）、remove 删草稿、publish 生效（草稿）；revise 修订（已生效，且还没有草稿）。
 * 工艺单的下载、预览不在这里：能看资料包就能看
 */
export type TechPackAction = 'edit' | 'remove' | 'publish' | 'revise'

/** 配料方式（tp_bom_item.sku_mode）：用哪个物料 SKU 怎么定 */
export type BomSkuMode = 'FIXED' | 'BY_COLOR' | 'BY_SIZE' | 'BY_COLOR_SIZE'

export const BOM_SKU_MODE: Record<BomSkuMode, string> = {
  FIXED: '固定',
  BY_COLOR: '随款色',
  BY_SIZE: '随尺码',
  BY_COLOR_SIZE: '随款色和尺码',
}

export const BOM_SKU_MODE_HINT: Record<BomSkuMode, string> = {
  FIXED: '所有颜色、尺码用同一个 SKU',
  BY_COLOR: '每个款色配一个 SKU',
  BY_SIZE: '每个尺码配一个 SKU，大码换规格用这个',
  BY_COLOR_SIZE: '每个款色的每个尺码配一个 SKU',
}

/** 用量方式（tp_bom_item.usage_mode）：统一 = 所有尺码一个用量；分码 = 每个尺码一个 */
export type BomUsageMode = 'UNIFORM' | 'BY_SIZE'

export const BOM_USAGE_MODE: Record<BomUsageMode, string> = {
  UNIFORM: '统一',
  BY_SIZE: '分码',
}

/** 核价按什么算（tp_tech_pack.cost_mode）：按外发 = 加工费取资料包上的加工费；按成品采购 = 加工费取成品单价（含料） */
export type CostMode = 'OUTSOURCE' | 'BUY'

export const COST_MODE: Record<CostMode, string> = {
  OUTSOURCE: '按外发算',
  BUY: '按成品采购算',
}

/**
 * 工艺单页签的文件分组（biz_attachment.category，RFC 011 §2、RFC 033 §5）：导入的工艺单、纸样和其他、导入的 BOM 表、工艺图。
 * 顺序就是页面上的顺序；types 是这一组收的扩展名（后端同样查一遍）。
 * CRAFT_SHEET 12-10 起叫"导入的工艺单"（上传工艺单 Excel 认尺寸表时自动加，以前传的文件照旧在里面）；
 * CRAFT_IMAGE 工艺图只收图片，画在尺寸表下面（CraftImages），不在文件那几组里
 */
export type PackFileCategory = 'CRAFT_SHEET' | 'PATTERN' | 'BOM_SOURCE' | 'CRAFT_IMAGE'

const SHEET_TYPES = ['xls', 'xlsx', 'pdf', 'jpg', 'jpeg', 'png', 'webp']
export const IMAGE_TYPES = ['jpg', 'jpeg', 'png', 'webp']

export const PACK_FILE_GROUPS: { category: PackFileCategory; label: string; types: string[] }[] = [
  { category: 'CRAFT_SHEET', label: '导入的工艺单', types: SHEET_TYPES },
  { category: 'PATTERN', label: '纸样和其他', types: [...SHEET_TYPES, 'prj', 'plt'] },
  { category: 'BOM_SOURCE', label: '导入的 BOM 表', types: SHEET_TYPES },
  { category: 'CRAFT_IMAGE', label: '工艺图', types: IMAGE_TYPES },
]

/** 一组最多挂几个 */
export const PACK_FILE_MAX = 20

/** 资料包操作记录里的动作叫法（DocLogList 的 actions）；状态叫法用 PACK_STATUS 的 label */
export const TECH_PACK_LOG_ACTIONS: Record<string, string> = {
  create: '新建',
  update: '保存',
  revise: '修订',
  publish: '生效',
  void: '被新版本替代',
  /** 11-18 去掉了导出 PDF，老记录里还有 */
  'export-pdf': '导出 PDF',
}

// ---------------------------------------------------------------- 版本列表（款式详情的资料包页签顶上）

/** 一个版本的要紧几项 */
export interface TechPackBrief {
  id: string
  stage: PackStage
  version: number
  status: PackStatus
  /** 本版说明，V2 起生效前必填 */
  versionNote: string | null
  publishByName: string | null
  /** 2026-11-15 10:30:00；没生效过是 null */
  publishTime: string | null
  createByName: string | null
  createTime: string
  updateTime: string
}

/** GET /api/tech-packs?styleId=：一个款的资料包概况。资料包页签、款式页顶上的"新颜色未配料"提示、基本信息里的"资料包核价"都用它 */
export interface TechPackOverview {
  styleId: string
  /** 全部版本，新版本在前 */
  packs: TechPackBrief[]
  /** 打开页签默认选哪一版：草稿 > 已生效 > 最新的一版；一个版本都没有是 null */
  defaultPackId: string | null
  /** 能不能新建：有 techpack:pack:add、款式没停用、还没有草稿。一个版本都没有时才出"建生产 BOM"按钮，有了就点"修订" */
  creatable: boolean
  /**
   * 已生效的生产 BOM 里"随款色""随款色和尺码"的行，还没给这些款色配料（款式后来加的颜色）。
   * 款式页顶上提示"新颜色 酒红 还没配料，订单不能下这个颜色"（PRD §6.2 规则 4）；没有生效的生产 BOM 时是空数组
   */
  unmatchedColors: ColorOption[]
  /** 资料包核价：已生效版的单件成本，unitCostPackId 是那一版。没有看成本权限、还没有生效的版本是 null */
  unitCost?: number | null
  unitCostPackId: string | null
}

// ---------------------------------------------------------------- 详情（物料清单、工艺单两个页签；核价另取）

/**
 * BOM 行实际用的一个物料 SKU（tp_bom_item_sku）。四种配料方式都在这里：
 * 固定 1 条（colorId、sizeCode 都是 null）；随款色每个款色 1 条；随尺码每个尺码 1 条；随款色和尺码每个款色 × 尺码 1 条
 */
export interface BomSku {
  /** 款色（款式的颜色）；固定、随尺码的是 null */
  colorId: string | null
  colorCode: string | null
  colorName: string | null
  colorHex: string | null
  /** 尺码；固定、随款色的是 null */
  sizeCode: string | null
  materialSkuId: string
  skuCode: string
  /** 物料 SKU 自己的颜色、规格，和物料名拼成"220g 斜纹棉-卡其" */
  skuColorName: string | null
  /** 物料 SKU 自己的颜色 id、色值（RFC 031：款色一列按它分组、画色块）；不分颜色的料是 null。后端 2026.12.05-8 起才有，老草稿里可能没有 */
  skuColorId?: string | null
  skuColorHex?: string | null
  skuSpec: string | null
  /** 物料 SKU 停用了：页面标红，生效时会被拦 */
  skuStatus: EnableStatus
  /** 这个 SKU 单独的参考单价，元 / 库存单位；null = 用行上的（一种拉链三个长度三个价就落在这里） */
  refPrice?: number | null
  /** SKU 图，没有用物料主图，都没有是 null */
  image: Attachment | null
}

export interface BomSkuForm {
  colorId: string | null
  sizeCode: string | null
  materialSkuId: string
  refPrice?: number | null
}

/** 物料清单的一行（tp_bom_item） */
export interface BomItem {
  id: string
  seq: number
  /** 部位，字典 bom_part */
  part: string
  materialId: string
  materialCode: string
  materialName: string
  /** 字典 material_type；FABRIC 面料、LINING 里料进核价的"面料"块，别的进"辅料" */
  materialType: string
  /** 物料停用了：页面标红，生效时会被拦 */
  materialStatus: EnableStatus
  skuMode: BomSkuMode
  usageMode: BomUsageMode
  /** 统一用量（库存单位 / 件）；分码的行是 null */
  usageQty: number | null
  /** 分码用量：尺码 → 用量；统一的行是 {} */
  sizeUsages: Record<string, number>
  /** 用量单位 = 物料的库存单位，字典 unit */
  unit: string
  /** 损耗率 %，3 表示 3% */
  lossPct: number
  source: MaterialSource
  /** 供应商；厂购的行一般是 null */
  supplierId: string | null
  /** 简称 */
  supplierName: string | null
  /** 参考单价，元 / 库存单位（价格档案、物料单价是按采购单位的，带过来时已经换算好）；没有是 null */
  refPrice?: number | null
  /** 默认单价取自哪条价格档案；手改了也留着 */
  priceSourceId: string | null
  priceTaxIncluded?: boolean
  priceFreightIncluded?: boolean
  remark: string | null
  skus: BomSku[]
  /**
   * 单件成本 = 基码用量 ×（1 + 损耗率）× 单价；随款色的行取第一个款色的 SKU 单价，随尺码的行取基码那个 SKU 的。
   * 厂购、客供的行，或者算不出来（没单价、没用量）是 null
   */
  unitCost?: number | null
  /** 缩略图：第一个配料 SKU 的图，没有用物料主图 */
  image: Attachment | null
}

/** 保存时一行 BOM。单位不用传，后端取物料的库存单位存一份 */
export interface BomItemForm {
  /** 已有行的 id；本地新加的行不带。 */
  id?: string
  part: string
  materialId: string
  skuMode: BomSkuMode
  usageMode: BomUsageMode
  usageQty: number | null
  sizeUsages: Record<string, number>
  lossPct: number
  source: MaterialSource
  supplierId: string | null
  refPrice?: number | null
  priceSourceId: string | null
  priceTaxIncluded?: boolean
  priceFreightIncluded?: boolean
  remark: string | null
  skus: BomSkuForm[]
}

/** 加一行、换物料、换供应商、换配料时，问后端这一行该带什么默认值（POST /api/tech-packs/{id}/bom-defaults 的一项） */
export interface BomDefaultReq {
  materialId: string
  /** 页面上选了的供应商；null = 用物料的默认供应商 */
  supplierId: string | null
  /** 这一行配到的物料 SKU（去重）；还没配是 [] */
  skuIds: string[]
}

/**
 * 一行 BOM 的默认值（按请求的顺序一一对应）。单价规则（PRD §6.4.3）：
 * 先取价格档案里这家供应商的现价，没有带物料 SKU 单价，再没有带物料参考单价。都换算成元 / 库存单位
 */
export interface BomDefault {
  materialId: string
  /** 物料的库存单位、采购单位、换算系数（1 采购单位 = n 库存单位），页面上提示"按采购单位是 xx 元/公斤"用 */
  unit: string
  purchaseUnit: string
  conversionFactor: number
  /** 请求里给了就是它，没给就是物料的默认供应商（可能是 null） */
  supplierId: string | null
  supplierName: string | null
  /** 物料的默认损耗率，没设是 0 */
  lossPct: number
  /** 物料的默认物料来源 */
  source: MaterialSource
  /** 行上的默认参考单价，元 / 库存单位；都没有是 null */
  refPrice?: number | null
  priceSourceId: string | null
  priceTaxIncluded?: boolean
  priceFreightIncluded?: boolean
  /** 默认单价从哪来：ARCHIVE 价格档案现价 / SKU 物料 SKU 单价 / MATERIAL 物料参考单价 / NONE 都没有 */
  priceFrom: 'ARCHIVE' | 'SKU' | 'MATERIAL' | 'NONE'
  /** 单价和行上不一样的 SKU（价格档案里单独定了价、SKU 有自己的单价），写进配料的 refPrice；和行上一样的不在这里 */
  skuPrices?: { materialSkuId: string; refPrice: number }[]
}

/** 工艺单页签的一个文件（biz_attachment）。url 带签名，直接下载；id 是预览用的 */
export interface PackFile {
  id: string
  category: PackFileCategory
  url: string
  thumbUrl: string | null
  name: string
  size: number
}

/** 保存时一个文件：先 upload 到 /api/files 拿 FileVO，再带上组。组里的顺序 = 数组里的顺序 */
export interface PackFileForm {
  /** 已经存在资料包上的有 id（预览要它），刚传的还没有；保存时不发 */
  id?: string
  category: PackFileCategory
  url: string
  thumbUrl: string | null
  name: string
  size: number
}

// ---------------------------------------------------------------- 工艺单：尺寸表、工艺说明（RFC 033）

/**
 * 工艺说明的段落（tp_craft_text.section）。包装方式不在这里（packingMode，字典 packing_mode）。
 * own：本款填的，没有公司标准；其余默认用公司标准，这一款不一样才改
 */
export type CraftSection =
  | 'CUT' | 'SEW' | 'DETAIL' | 'QUALITY' | 'BUTTON' | 'PRESS' | 'LABEL' | 'LABEL_POS' | 'HEAT_LABEL' | 'PACK_NOTE' | 'NOTE'

export const CRAFT_SECTIONS: { section: CraftSection; label: string; own?: boolean }[] = [
  { section: 'CUT', label: '裁剪要求' },
  { section: 'SEW', label: '缝制要求' },
  { section: 'DETAIL', label: '部位工艺细则', own: true },
  { section: 'QUALITY', label: '做工品质' },
  { section: 'BUTTON', label: '锁钉要求' },
  { section: 'PRESS', label: '整烫说明' },
  { section: 'LABEL', label: '缝制唛' },
  { section: 'LABEL_POS', label: '洗唛位置', own: true },
  { section: 'HEAT_LABEL', label: '烫标' },
  { section: 'PACK_NOTE', label: '包装说明', own: true },
  { section: 'NOTE', label: '注意' },
]

/**
 * 导出的第 2、3 页怎么排（照甲方原来的工艺单，RFC 033 §4.1）：一页几组，一组左边一个组名、右边几项。
 * PACK 是包装方式（packingMode），其余是 CraftSection。页面上的工艺说明也照这个分块
 */
export const CRAFT_PAGES: { title: string; groups: { label: string; items: (CraftSection | 'PACK')[] }[] }[] = [
  { title: '车间缝制', groups: [
    { label: '车间缝制 / 裁剪', items: ['CUT', 'SEW', 'DETAIL', 'QUALITY'] },
    { label: '注意', items: ['NOTE'] },
  ] },
  { title: '后道', groups: [
    { label: '锁钉 / 后道', items: ['BUTTON', 'PRESS'] },
    { label: '洗唛 / 烫标', items: ['LABEL', 'LABEL_POS', 'HEAT_LABEL'] },
    { label: '包装', items: ['PACK', 'PACK_NOTE'] },
    { label: '注意', items: ['NOTE'] },
  ] },
]

/**
 * 尺寸表的一行：一个部位（tp_size_chart_row + tp_size_chart_value）。
 * 公差：tolPlus 往上、tolMinus 往下，都是正数；上下一样两个数相同（显示 ±1）；没写两个都是 null。
 * 输入、显示的写法见 views/style/style/craftTol.ts
 */
export interface SizeChartRow {
  /** 部位，1–32 个字，一张表里不重复 */
  part: string
  tolPlus: number | null
  tolMinus: number | null
  /** 测量方法，最多 100 字 */
  method: string | null
  /** 尺码 → 数（cm，最多两位小数，0–1000）或 '/'（这个码没有这个部位）。没填的码不出现 */
  values: Record<string, number | '/'>
  /** 拆开过的码：和前一个码数一样也不合成一格（RFC 033 §3.5）。前一个码指尺码组顺序里的前一个 */
  splits: string[]
}

/** 工艺说明的一段 */
export interface CraftText {
  section: CraftSection
  content: string
  /**
   * true：这一款用公司标准，content 是标准的字（草稿给现在的标准，生效版给生效时存下的）；
   * false：本款填的、本款改过的。本款填的段（own）总是 false
   */
  standard: boolean
}

/** 资料包详情里的工艺单 */
export interface CraftContent {
  /** 按排的顺序 */
  sizeChart: SizeChartRow[]
  /** 11 段都给，按 CRAFT_SECTIONS 的顺序；没写的 content 是 '' */
  texts: CraftText[]
  /** 包装方式，字典 packing_mode 的值；没选是 null */
  packingMode: string | null
  /** 用的公司标准是哪天改的（草稿是现在的，生效版是生效时的）；没设过公司标准是 null */
  standardTime: string | null
}

/** 保存时发的工艺单。null = 不动（老页面） */
export interface CraftForm {
  /** 整张覆盖。尺码要在款式的尺码组里（不在的 1000 列出来）；最多 60 行 */
  sizeChart: SizeChartRow[]
  /** 只发本款填的、本款改过的段；用标准的不发。和现在的公司标准一字不差的，后端当成用标准、不存。每段最多 4000 字 */
  texts: { section: CraftSection; content: string }[]
  packingMode: string | null
}

/** 加部位的下拉：以前工艺单里用过的部位（GET /api/tech-packs/size-parts），方法、公差取最近一次用的 */
export interface SizePartOption {
  name: string
  method: string | null
  tolPlus: number | null
  tolMinus: number | null
  /** 用过的款数，下拉按它排 */
  styleCount: number
}

/** 新草稿的尺寸表空着时，照同品类上一款带部位（GET /api/tech-packs/{id}/size-parts-suggest；没有是 null） */
export interface SizePartSuggest {
  styleId: string
  styleCode: string
  /** 那一款的品类（本品类没有、往上一级找到的写上一级） */
  categoryName: string
  /** 只有部位、方法、公差，values 是空的 */
  rows: SizeChartRow[]
}

// ---------------------------------------------------------------- 从工艺单 Excel 认（POST /api/tech-packs/{id}/craft-import）

/** 认出来的那一栏的一条：ok 打勾、info 灰点、warn 琥珀 */
export interface CraftImportNote {
  level: 'ok' | 'info' | 'warn'
  text: string
}

/** 文件里一张像尺寸表的表 */
export interface CraftImportTable {
  index: number
  /** 在哪一页（sheet 名）、哪里：「尺寸标准指示」第 4 行是尺码（尺码横排） */
  where: string
  /** 表上方标题里的款号，没有是 null（同一页并排着另一款的表时靠它分） */
  code: string | null
}

/**
 * 认出来的尺码组（RFC 033 §3.1）。表里的码先规整再比：全角半角、大小写、空格；2XL = XXL、3XL = XXXL、4XL = XXXXL。
 * MATCH：都在款式的尺码组里；OTHER_GROUP：有不在里面的码，找到了装得下的尺码组（码一样的优先，其次多出来的最少）；
 * NO_GROUP：一个尺码组都装不下
 */
export interface CraftSizeGroupMatch {
  status: 'MATCH' | 'OTHER_GROUP' | 'NO_GROUP'
  /** 表里的码，按表里的顺序，写法照款式尺码组的（对得上的）或规整过的（对不上的） */
  sizes: string[]
  /** 不在款式尺码组里的码：页面上标红"不在尺码组里"，保存时不存 */
  extra: string[]
  /** OTHER_GROUP：对上的尺码组 */
  groupId: string | null
  groupName: string | null
  /** 款式能一步换成这个尺码组：有 style:style:edit 和 style:style:remove。真换的时候 SKU 删不掉（下过单）还是 1000 */
  canSwitch: boolean
  /** NO_GROUP：有 basic:basics:add，能"用这些码建尺码组" */
  canCreate: boolean
  /** 建尺码组时带的基码：表里标了"基码"的那个，没标取中间那个 */
  baseSize: string | null
}

/** 认出来的一行。values、splits 的意思和 SizeChartRow 一样（values 的键是款式尺码组的写法，extra 的码照原样） */
export interface CraftImportRow extends SizeChartRow {
  /** 从合并单元格读出来的码 */
  merged: string[]
  /** 号型同身高、空着，沿用了上一码的码（页面上浅色标） */
  filled: string[]
  /** 读不出来的格子：码 → 原样的字（不进 values） */
  bad: Record<string, string>
  /** 公差格原样的字；读不出来时 tolPlus、tolMinus 是 null、tolBad 是 true */
  tolText: string | null
  tolBad: boolean
}

/** 认的结果：只解析、不写库。页面把它填进草稿（保存才算数），能撤销 */
export interface CraftImport {
  fileName: string
  /** 认出来的那一栏，按顺序显示 */
  notes: CraftImportNote[]
  /** 文件里像尺寸表的几张（至少 3 个数的） */
  tables: CraftImportTable[]
  /** 用的是 tables 里的第几张；一张都没认出来是 null（notes 里说为什么），这时 sizeChart 是空的 */
  table: number | null
  /** 表里的方向：H 尺码横排、V 尺码竖排（页面上怎么排照款式的码数，不照它） */
  direction: 'H' | 'V' | null
  /** 表上的款号、款式名称（没有取文件名里的），和这一款对不上时 notes 里有一条 warn */
  code: string | null
  name: string | null
  sizeGroup: CraftSizeGroupMatch
  sizeChart: CraftImportRow[]
  /** 认出来的段落（没认出来的段不在里面）；standard = 和现在的公司标准一字不差 */
  texts: CraftText[]
  /** 包装方式（"平铺""挂装"后面打了 √ 的），字典值；没有是 null */
  packingMode: string | null
}

// ---------------------------------------------------------------- 公司标准（GET / PUT /api/craft-standard）

export interface CraftStandard {
  /** 有标准的 8 段（CRAFT_SECTIONS 里不是 own 的），按顺序；没写的 content 是 '' */
  texts: { section: CraftSection; content: string }[]
  /** 标题格式：{yy} 款式年份后两位、{season} 季节的名字；默认 "{yy}{season}工艺单" */
  titleFormat: string
  /** 导出时每页标题左边的 logo */
  logo: FileVO | null
  /** 测量方法、用针与针距两份参考文件（不进导出，工厂要的话从这里下载） */
  refMeasure: FileVO | null
  refNeedle: FileVO | null
  updateByName: string | null
  /** 没设过是 null */
  updateTime: string | null
}

export interface CraftStandardForm {
  texts: { section: CraftSection; content: string }[]
  titleFormat: string
  logo: FileVO | null
  refMeasure: FileVO | null
  refNeedle: FileVO | null
}

/** 从一份工艺单 Excel 取公司标准（POST /api/craft-standard/from-excel）：各段文字；不写库，看过再保存 */
export interface CraftStandardFromExcel {
  texts: { section: CraftSection; content: string }[]
  notes: CraftImportNote[]
}

/** GET /api/tech-packs/{id}：一个版本的单头、物料清单、工艺单文件。核价另取（要看成本的权限） */
export interface TechPackDetail {
  /** 物料清单能从照片、PDF 识别（AI 功能开着、配了识别模型，RFC 023 §3）：导入对话框里多一个"传照片、PDF" */
  bomRecognizable: boolean
  /** 颜色尺码取自哪里：LIVE 草稿取款式现在的，SNAPSHOT 生效时记下的，LEGACY 升级前生效的老版本 */
  contextSource: 'LIVE' | 'SNAPSHOT' | 'LEGACY'
  id: string
  styleId: string
  styleCode: string
  styleName: string
  /** 简称 */
  aliasName: string | null
  stage: PackStage
  version: number
  status: PackStatus
  versionNote: string | null
  /** 排版利用率 %，只记录 */
  utilPct: number | null
  publishBy: string | null
  publishByName: string | null
  publishTime: string | null
  createByName: string | null
  createTime: string
  updateTime: string
  /** 乐观锁：保存草稿、生效都带回去，对不上 1002（tp_tech_pack 的 version 是版本号，所以锁叫这个名字） */
  versionLock: number
  /** 款式尺码组的尺码，按顺序；分码用量、随尺码配料按它出列 */
  sizes: string[]
  /** 尺码组的基码：单件成本按它的用量算 */
  baseSize: string
  /** 本版次的颜色集合，按顺序；随款色配料按它出行，"按颜色"视图按它选 */
  colors: ColorOption[]
  bomItems: BomItem[]
  /** 工艺单页签的文件，按组（PACK_FILE_GROUPS 的顺序）、组里按排的顺序 */
  files: PackFile[]
  /** 工艺单：尺寸表、工艺说明、包装方式（RFC 033） */
  craft: CraftContent
  /** 单件成本（和核价页签的合计一样）。没有看成本权限时字段省略，页面不显示 */
  unitCost?: number | null
  actions: TechPackAction[]
}

// ---------------------------------------------------------------- 核价（要 techpack:cost:query）

/** 核价的一行物料（从物料清单算出来的，不存） */
export interface CostRow {
  bomItemId: string
  seq: number
  part: string
  materialId: string
  materialName: string
  /** 按这次算的颜色取到的物料 SKU；没配料是 null */
  materialSkuId: string | null
  skuCode: string | null
  skuColorName: string | null
  skuSpec: string | null
  source: MaterialSource
  /** 基码用量（统一用量的行就是统一用量），库存单位 */
  usageQty: number
  unit: string
  lossPct: number
  /** 用的单价，元 / 库存单位：配料上单独的价 > 行上的价；都没有是 null */
  price?: number | null
  priceTaxIncluded?: boolean
  priceFreightIncluded?: boolean
  /** 计不计入合计：只有自购的行计入；厂购的显示"含在加工价里"，客供的显示"客户出" */
  counted: boolean
  /** 单件成本；不计入的是 0 */
  cost?: number
}

/** 核价的"其他费用"一项（tp_cost_item）：印绣花外加工、运费、包装这类按件摊的钱 */
export interface CostItem {
  id: string
  seq: number
  name: string
  /** 元 / 件 */
  amount?: number
  remark: string | null
}

export interface CostItemForm {
  name: string
  amount?: number
  remark: string | null
}

/** 四块和合计（元 / 件，两位小数） */
export interface CostSummary {
  fabric: number
  trim: number
  labor: number
  other: number
  total: number
}

/** GET /api/tech-packs/{id}/cost?colorId=：核价页签（PRD §6.4.5、架构 §4.9）。都是打开时现算的 */
export interface TechPackCost {
  techPackId: string
  baseSize: string
  /** 这次按哪个颜色算的（随款色的行各颜色单价可能不一样）：请求没给就是款式的第一个颜色；款式没有颜色是 null */
  colorId: string | null
  costMode: CostMode
  /** 存着的成品单价，元 / 件；没填是 null */
  buyPrice?: number | null
  /**
   * 价格档案里款式默认加工厂做这个款"包工包料"的现价；款式没设默认加工厂、档案里没有是 null。
   * 按成品采购算且没填成品单价时加工费用它；按外发算时页面显示成一行"成品采购参考价"，不计入
   */
  buyPriceDefault: number | null
  defaultFactoryId: string | null
  defaultFactoryName: string | null
  fabricRows: CostRow[]
  trimRows: CostRow[]
  /** 存着的加工费，元 / 件（按外发算时用）；没填是 null，核价按 0 算（Q50：不从价格档案带清加工、半包价） */
  laborPrice?: number | null
  /** 加工费备注，如"清加工 38，半包 45"；没填是 null */
  laborNote?: string | null
  otherItems: CostItem[]
  summary: CostSummary
  /** 款式的吊牌价；倍率 = 吊牌价 ÷ 单件成本，两位小数；没吊牌价或单件成本是 0 时 ratio 是 null */
  tagPrice: number | null
  ratio: number | null
  /** 参考单价的口径不一样（有的含税有的不含、有的含运有的不含）：照录入的数加总，页面上标出来（PRD §6.4.5） */
  mixedBasis: boolean
}

/** 保存时的核价部分：没有看成本权限的人发 null（见 TechPackSaveForm.cost） */
export interface TechPackCostForm {
  costMode: CostMode
  /** 成品单价，元 / 件；按外发算时也照存 */
  buyPrice?: number | null
  /** 加工费，元 / 件；按成品采购算时也照存 */
  laborPrice?: number | null
  /** 加工费备注，255 字以内 */
  laborNote?: string | null
  items: CostItemForm[]
}

// ---------------------------------------------------------------- 保存、生效

/** 保存草稿（PUT /api/tech-packs/{id}）：整版覆盖，单头可改的几项 + 物料清单的全部行 + 工艺单文件 */
export interface TechPackSaveForm {
  versionLock: number
  versionNote: string | null
  utilPct: number | null
  bomItems: BomItemForm[]
  /** 工艺单页签的全部文件，按组整组替换；放错组、一组超过 20 个回 1000 */
  files: PackFileForm[]
  /** 工艺单（RFC 033）。null = 不动 */
  craft: CraftForm | null
  /** 核价的手填部分。null = 这次不动核价（没有看成本权限的人省略该字段）；有权限的人发整份 */
  cost: TechPackCostForm | null
}

/**
 * 生效前检查、生效没通过（1000）时 data 里的一条：row 是物料清单第几行（从 1 起），0 说的是整个资料包（如"V2 起要写本版说明"）。
 * 工艺单的几条（RFC 033 §3.4）是提醒，blocking = false，不拦生效、生效接口的 1000 里没有它们
 */
export interface PublishProblem {
  row: number
  message: string
  /** BOM_ROW 物料清单的行或整版（row）；SIZE_CHART 尺寸表（size 是哪个码，null 是整张表）；CRAFT_TEXT 工艺说明（section 是哪一段） */
  kind: 'BOM_ROW' | 'SIZE_CHART' | 'CRAFT_TEXT'
  /** false：提醒，不拦生效 */
  blocking: boolean
  size: string | null
  section: CraftSection | null
}

// ---------------------------------------------------------------- 从 BOM 表导入（POST /api/tech-packs/{id}/bom-import）

/** 导入预览一行的状态：OK 认出来了，CHECK 能导但要看一下（notes），UNMATCHED 没认出物料，要先挑或者新建 */
export type BomImportStatus = 'OK' | 'CHECK' | 'UNMATCHED'

export const BOM_IMPORT_STATUS: Record<BomImportStatus, { label: string; tone: StatusTone }> = {
  OK: { label: '认出来了', tone: 'done' },
  CHECK: { label: '要看一下', tone: 'pending' },
  UNMATCHED: { label: '没认出来', tone: 'danger' },
}

/** 导入结果：只解析、不写库。页面上改过、点"加进物料清单"以后和手填的一样走保存 */
export interface BomImport {
  /** 文件里的每一张 sheet；bom = false 的不能选（找不到表头） */
  sheets: { index: number; name: string; title: string | null; bom: boolean }[]
  /** 用的是哪一张（自动对上的或者指定的） */
  sheet: number
  rows: BomImportRow[]
  /** 汇总块的加工费；鞋类 BOM 是几个"（加工）"块加起来。没写、没有看成本权限是 null */
  laborPrice?: number | null
  /** 加工费是几块合起来的：各块的数，如"冲裁及手工 2 + 针车 8 + 成型 10"，填进加工费备注；别的是 null */
  laborNote?: string | null
  /** 汇总块里的运费、鞋类 BOM 的包装这种费用块，带成核价的其他费用；没有看成本权限是 [] */
  fees: { name: string; amount: number }[]
}

export interface BomImportRow {
  /** Excel 里的行号，从 1 起；人工挑物料时 picks 用它 */
  line: number
  /** 表里原样写的字。price 没有看成本权限时是 null */
  source: {
    section: string
    name: string
    spec: string
    color: string
    price: string | null
    unit: string
    usage: string
    loss: string
    supplier: string
    remark: string
  }
  /** 认出来的物料行，和详情里的 bomItems 一个样子，只是没有 id；没认出物料是 null */
  item: Omit<BomItem, 'id' | 'seq' | 'unitCost' | 'image'> | null
  status: BomImportStatus
  notes: string[]
}

// ---------------------------------------------------------------- 工艺单 Excel 预览（GET /api/tech-packs/{id}/files/{fileId}/preview）

/** 一份 Excel 的表格数据：后端用 POI 读、前端画（RFC 011 §2.3）。格子的字一律当文本画 */
export interface ExcelBook {
  sheets: ExcelSheet[]
  /** 超出 20 个没读的 sheet 数 */
  moreSheets: number
}

export interface ExcelSheet {
  name: string
  /** 在 Excel 里是隐藏的 */
  hidden: boolean
  /** 每列宽、每行高，像素；隐藏的是 0 */
  colWidths: number[]
  rowHeights: number[]
  /** 有字、或者有底色边框的格子；r、c 从 0 起，v 是 Excel 里显示的字，s 是 styles 的下标 */
  cells: { r: number; c: number; v: string; s: number | null }[]
  styles: ExcelStyle[]
  /** 合并单元格：左上角 r、c，占 rs 行 cs 列 */
  merges: { r: number; c: number; rs: number; cs: number }[]
  /** 图片：左上角 x、y 和宽高（像素），data 是 data:image/...;base64,... */
  images: { x: number; y: number; w: number; h: number; data: string }[]
  /** 超出 500 行、60 列没画的行数、列数；没画的图片张数 */
  moreRows: number
  moreCols: number
  skippedImages: number
}

/** 格子样式：fs 字号（磅）总有，其余只出和默认不一样的项 */
export interface ExcelStyle {
  b: boolean | null
  i: boolean | null
  fs: number | null
  /** 字色、底色 #rrggbb */
  fc: string | null
  bg: string | null
  ha: 'left' | 'center' | 'right' | null
  va: 'top' | 'middle' | 'bottom' | null
  wrap: boolean | null
  /** 四边有没有线 */
  bt: boolean | null
  br: boolean | null
  bb: boolean | null
  bl: boolean | null
}

// ---------------------------------------------------------------- 按款看成本（/costing）

/** 一个款一行：取已生效的生产 BOM；没有的款不列 */
export interface StyleCostRow {
  styleId: string
  styleCode: string
  styleName: string
  aliasName: string | null
  image: Attachment | null
  techPackId: string
  stage: PackStage
  version: number
  fabric: number
  trim: number
  labor: number
  other: number
  total: number
  tagPrice: number | null
  /** 吊牌价 ÷ 单件成本，两位小数；没吊牌价或单件成本是 0 时 null */
  ratio: number | null
}

export interface StyleCostQuery {
  /** 品类线（几条线的人才有这个筛选，RFC 013 §2） */
  productLine?: string
  /** 款号、名称、花名；一次查几个（README §3.2）时款号精确查 */
  keyword?: string
  /** 品类，含下级 */
  categoryId?: string | null
  /** 字典 brand */
  brand?: string
  year?: number | null
  /** 字典 season */
  season?: string
}
