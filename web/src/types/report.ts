import type { MaterialSkuBrief } from './inventory'

/** 报表（甲方 11-27 答 Q66、Q67、Q53，RFC 019 §3）。都是后端现算的 */

/** 供应商绩效的筛选：按约定交期落在这段时间里的单算；次品率按这段时间里的回货 */
export interface PerfQuery {
  from: string
  to: string
  /** 供应商编码、简称、名称 */
  keyword?: string
}

/** 物料供应商的采购到货及时率：按采购行。合计行 supplierId 是 null */
export interface PurchasePerfRow {
  supplierId: string | null
  supplierCode: string | null
  supplierShortName: string | null
  /** 算进来的行（准时 + 逾期） */
  lineCount: number
  onTimeCount: number
  lateCount: number
  /** 交期还没到、也没到齐的行（不算） */
  pendingCount: number
  /** 百分数，一位小数；没有算进来的是 null */
  onTimeRate: number | null
  /** 逾期的平均晚几天 */
  avgLateDays: number | null
}

/** 加工厂的交期达成率、次品率。合计行 factoryId 是 null */
export interface FactoryPerfRow {
  factoryId: string | null
  factoryCode: string | null
  factoryShortName: string | null
  orderCount: number
  onTimeCount: number
  lateCount: number
  pendingCount: number
  onTimeRate: number | null
  dueQty: number
  /** 交期当天及之前回的良品 */
  qtyByDue: number
  qtyRate: number | null
  receiptQty: number
  defectQty: number
  defectRate: number | null
}

export interface PerfResult<T> {
  rows: T[]
  total: T
}

/** 各品类线在做的件数：一行一个品类线 × 一级品类 */
export interface LineWipRow {
  productLine: string
  categoryId: string | null
  categoryName: string | null
  orderCount: number
  /** 还没回的件数 */
  wipQty: number
  /** 其中已经过了交期的 */
  lateQty: number
  /** 这个月新排的件数 */
  monthNewQty: number
  /** 这个月回的良品 */
  monthGoodQty: number
}

/** 呆滞料：一个物料仓 × 一个物料 SKU */
export interface StaleMaterialRow extends MaterialSkuBrief {
  warehouseId: string
  warehouseName: string
  qty: number
  /** 最后一次出入库（盘点不算）；没有记录是 null */
  lastDate: string | null
  idleDays: number | null
  unitPrice: number | null
  amount: number | null
}

export interface StaleMaterialQuery {
  /** 多少天没动算呆滞；不传按设置的默认 */
  days?: number
  warehouseId?: string
  keyword?: string
}

/** 订单毛利：销售额 − 按资料包核价估的成本 */
export interface OrderMarginRow {
  id: string
  no: string
  brand: string | null
  productLine: string | null
  orderDate: string
  status: string
  totalQty: number
  currency: string | null
  salesAmount: number
  costAmount: number
  /** 算不了成本的件数（资料包没锁、核价算不出来） */
  costMissingQty: number
  /** 外币单是 null：没有汇率，不算 */
  margin: number | null
  marginRate: number | null
}

export interface OrderMarginQuery {
  from: string
  to: string
  /** 订单号、客户订单号、品牌 */
  keyword?: string
  productLine?: string
}

/** 这一页，和筛出来的全部单的合计（合计只算人民币的单） */
export interface OrderMarginPage {
  list: OrderMarginRow[]
  total: number
  salesAmount: number
  costAmount: number
  margin: number
  marginRate: number | null
  costMissingOrders: number
  /** 外币单几张：不算毛利、不进合计 */
  foreignOrders: number
}

/** 采购到货（/purchase-arrival，RFC 023 §18）：一行是采购单的一行明细 */
export type ArrivalState = 'NONE' | 'PARTIAL' | 'DONE' | 'ENDED'
export const ARRIVAL_STATE: Record<ArrivalState, { label: string; tone: 'pending' | 'progress' | 'done' | 'closed' }> = {
  NONE: { label: '未到货', tone: 'pending' },
  PARTIAL: { label: '部分到货', tone: 'progress' },
  DONE: { label: '已到齐', tone: 'done' },
  /** 没到齐，但采购单已完成或结案：不会再送，不算进待送货合计 */
  ENDED: { label: '没到齐已结束', tone: 'closed' },
}

export interface ArrivalQuery {
  /** 采购单号、物料编码、名称、SKU 码 */
  keyword?: string
  supplierId?: string | null
  buyerId?: string | null
  companyId?: string | null
  /** 下单日期 */
  dateFrom?: string
  dateTo?: string
  /** OPEN 没到齐（页面默认）/ DONE 已到齐 / 不传全部 */
  state?: 'OPEN' | 'DONE'
}

export interface ArrivalRow {
  purchaseOrderId: string
  purchaseNo: string
  orderDate: string
  companyName: string
  supplierId: string
  supplierName: string
  materialCode: string
  materialName: string
  colorName: string | null
  spec: string | null
  /** 采购单位 */
  unit: string
  qty: number
  /** 净入库（入库减退货） */
  inQty: number
  /** 冲抵（RFC 014）：别的单的货算到这单 / 这单的货算到别的单 */
  offsetIn: number
  offsetOut: number
  /** 待送货 = 数量 − 净入库 − 冲入 + 冲出，不小于 0 */
  pendingQty: number
  /** 约定交货日 */
  deliveryDate: string | null
  /** 供应商说的预计到货日 */
  expectedDate: string | null
  state: ArrivalState
  buyerName: string | null
}

export interface ArrivalPage {
  list: ArrivalRow[]
  total: number
  /** 按单位合计（单位不同不能加在一起） */
  sums: { unit: string; qty: number; inQty: number; pendingQty: number }[]
}
