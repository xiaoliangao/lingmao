// basic 域（基础资料）的返回，和后端 module/basic/dto、entity 一一对应。字段名、可能为 null 的地方都照后端写。
// 数量、单价这些 NUMERIC 列后端发的是 JSON 数字，显示一律走 utils/format.ts
import type { Attachment } from '@/types/biz'

/** 主数据的状态：1 启用 0 停用 */
export type EnableStatus = 0 | 1

/** 主体公司（bas_company） */
export interface Company {
  id: string
  code: string
  name: string
  shortName: string
  creditCode: string | null
  address: string | null
  phone: string | null
  status: EnableStatus
  updateTime: string
}

/** 主体公司下拉（GET /api/companies/options，登录即可） */
export interface CompanyOption {
  id: string
  code: string
  shortName: string
}

export interface Color {
  id: string
  /** 2-3 位，进 SKU 码，建好不改 */
  code: string
  name: string
  /** 色系，字典 color_family */
  family: string | null
  /** #RRGGBB */
  hex: string | null
  status: EnableStatus
  /** 添加人昵称，null = 系统（RFC 028 #11） */
  createByName?: string | null
  createTime?: string | null
}

export interface ColorOption {
  id: string
  code: string
  name: string
  hex: string | null
}

/**
 * 品类、物料分类的树。物料分类的二级必有 code（物料编码的前缀）；品类的 code 选填（款号规则里有"品类编码"一段时用，RFC 018）。
 * 后端不发 null 字段：顶层没有 parentId，没填编码的没有 code
 */
export interface TreeNode {
  id: string
  parentId?: string | null
  code?: string | null
  name: string
  level: number
  sort: number
  status: EnableStatus
  children?: TreeNode[]
}

export interface SizeGroup {
  id: string
  name: string
  baseSize: string
  status: EnableStatus
  /** 按顺序 */
  sizes: string[]
}

export type WarehouseType = 'MATERIAL' | 'PRODUCT' | 'FACTORY'

export const WAREHOUSE_TYPE_LABEL: Record<WarehouseType, string> = {
  MATERIAL: '物料仓',
  PRODUCT: '成品仓',
  FACTORY: '工厂仓',
}

export interface Warehouse {
  id: string
  code: string
  name: string
  type: WarehouseType
  /** 工厂仓绑的供应商 */
  factoryId: string | null
  factoryName: string | null
  address: string | null
  keeperId: string | null
  keeperName: string | null
  phone: string | null
  status: EnableStatus
  remark: string | null
  updateTime: string
}

export interface WarehouseOption {
  id: string
  code: string
  name: string
  type: WarehouseType
  factoryId: string | null
}

/** 物料的默认来源。CUSTOMER_SUPPLIED（客供）是代工用的，代工开关关着时不收 */
export type MaterialSource = 'PURCHASE' | 'FACTORY' | 'CUSTOMER_SUPPLIED'

export const MATERIAL_SOURCE_LABEL: Record<MaterialSource, string> = {
  PURCHASE: '自购',
  FACTORY: '厂购',
  CUSTOMER_SUPPLIED: '客供',
}

/** 物料列表查询条件（GET /api/materials，导出同口径） */
export interface MaterialQuery {
  keyword?: string
  categoryId?: string
  materialType?: string
  /** 默认供应商 id */
  defaultSupplierId?: string | null
  status?: number
  /** 导出选中的 */
  ids?: string[]
}

/** 物料列表的一行（MaterialListVO） */
export interface MaterialRow {
  id: string
  code: string
  /** 领猫编码，从领猫导入的才有（RFC 012 §4.2） */
  legacyCode: string | null
  name: string
  categoryId: string
  categoryCode: string
  categoryName: string
  parentCategoryName: string | null
  materialType: string
  stockUnit: string
  purchaseUnit: string
  conversionFactor: number
  widthCm: number | null
  weightGsm: number | null
  composition: string | null
  fabricFunction: string | null
  withTag: boolean | null
  /** 功能吊牌的名称，几个用顿号隔开；withTag 是 true 才有 */
  tagNames: string | null
  defaultSupplierId: string | null
  defaultSupplierName: string | null
  supplierItemNo: string | null
  refPrice?: number | null
  status: EnableStatus
  skuCount: number
  updateTime: string
  image: Attachment | null
}

/** 物料本身（bas_material） */
export interface Material {
  id: string
  code: string
  /** 领猫编码，从领猫导入的才有；按它也能搜到（RFC 012 §4.2） */
  legacyCode: string | null
  name: string
  categoryId: string
  materialType: string
  stockUnit: string
  purchaseUnit: string
  conversionFactor: number
  widthCm: number | null
  weightGsm: number | null
  composition: string | null
  texture: string | null
  /** 面料功能，文字；面料、里料才有（RFC 012 §5.1） */
  fabricFunction: string | null
  /** 带不带功能性吊牌（领猫叫"是否带吊牌"），null = 没填 */
  withTag: boolean | null
  /** 功能吊牌的名称，几个用顿号隔开；withTag 是 true 才有（甲方 11-21） */
  tagNames: string | null
  defaultSupplierId: string | null
  supplierItemNo: string | null
  refPrice?: number | null
  moq: number | null
  minPackQty: number
  leadDays: number | null
  year: number | null
  season: string | null
  defaultSource: MaterialSource
  defaultLossPct: number | null
  reservePct: number | null
  status: EnableStatus
  remark: string | null
  /** 领猫导入的附加属性，原样存着，只看 */
  legacyAttrs: Record<string, string> | null
  createTime: string
  updateTime: string
}

export interface MaterialSku {
  id: string
  code: string
  /** 领猫编码，从领猫导入的才有 */
  legacyCode: string | null
  colorId: string | null
  colorCode: string | null
  colorName: string | null
  colorHex: string | null
  spec: string | null
  specCode: string | null
  supplierColorNo: string | null
  supplierItemNo: string | null
  /** 空 = 和物料的参考单价一样 */
  price?: number | null
  safetyStock: number | null
  status: EnableStatus
  remark: string | null
  image: Attachment | null
}

export interface MaterialDetail {
  material: Material
  categoryCode: string
  categoryName: string
  parentCategoryName: string | null
  defaultSupplierName: string | null
  skus: MaterialSku[]
  images: Attachment[]
}

/** 选物料 SKU 弹窗（DataPick）的一行：启用物料的启用 SKU。price 是 SKU 单价，空的用物料参考单价；image 是 SKU 图，没有用物料主图 */
export interface MaterialPickRow {
  skuId: string
  skuCode: string
  materialId: string
  materialCode: string
  materialName: string
  materialType: string
  categoryId: string
  categoryName: string
  colorId: string | null
  colorCode: string | null
  colorName: string | null
  colorHex: string | null
  spec: string | null
  stockUnit: string
  purchaseUnit: string
  conversionFactor: number
  price?: number | null
  image: Attachment | null
  /** 传了 supplierId、物料的默认供应商就是这家时 true（这些排在前面，RFC 027） */
  supplierMatch: boolean
}

/** 物料详情"用到它的款式"（GET /api/materials/{id}/styles，RFC 027）：生效版和草稿各占一行 */
export interface MaterialStyleRow {
  styleId: string
  styleCode: string
  styleName: string
  styleStatus: 'DRAFT' | 'ENABLED' | 'DISABLED'
  image: Attachment | null
  packId: string
  packVersion: number
  packStatus: 'DRAFT' | 'EFFECTIVE'
  /** 物料清单里用到它的行数（同一行配几个 SKU 只算一行） */
  usedRows: number
}

/** 按物料挑（物料清单选料，RFC 023 §15）：一个物料一行，带它启用的 SKU */
export interface MaterialGroupPickRow {
  materialId: string
  code: string
  name: string
  categoryName: string
  materialType: string
  /** 库存单位 */
  unit: string
  defaultSupplierId: string | null
  defaultSupplierName: string | null
  /** 参考单价，看成本才有 */
  refPrice?: number | null
  image: Attachment | null
  /** 启用的 SKU，按 SKU 码排 */
  skus: MaterialGroupPickSku[]
}

export interface MaterialGroupPickSku {
  id: string
  code: string
  colorId: string | null
  colorCode: string | null
  colorName: string | null
  colorHex: string | null
  spec: string | null
  status: EnableStatus
}

/** 建档查重的一条（只提示不拦） */
export interface MaterialDup {
  id: string
  code: string
  name: string
  supplierItemNo: string | null
  defaultSupplierName: string | null
  /** 同分类同名 / 同供应商同货号 */
  reason: string
}

/** BOM 部位（资料 › 基础 › 部位，RFC 024 §7）：底下是字典 bom_part，BOM 行存 value */
export interface BomPart {
  value: string
  label: string
  sort: number
  /** 1 启用 0 停用：停用的下拉里不出，老的 BOM 行照旧显示 */
  status: EnableStatus
  /** 内置的（程序要用到的）：能改名，不能停用 */
  builtin: boolean
  /** 添加人昵称，null = 系统（RFC 028 #11） */
  createByName?: string | null
  createTime?: string | null
}

export interface BomPartForm {
  label: string
  /** 新建时不传排最后 */
  sort?: number | null
}
