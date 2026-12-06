import type { InvDocType, StockMovementRow, StockRow, StockSummaryRow } from '@/types/inventory'

/**
 * 库存页批量建单与报表钻取的纯逻辑（不依赖 Vue / Element Plus，供单测直接覆盖）。
 */

/** 库存明细批量发起手工单据的类型：均满足 INV_DOC_TYPE 中 sourceRequired=false 且带出仓（from） */
export type StockDocDraftType = Extract<InvDocType, 'TRANSFER' | 'OTHER_OUT' | 'RETURN_IN'>

export interface StockDocDraftItem {
  materialSkuId: string
  skuCode: string
  materialName: string
  colorName: string | null
  spec: string | null
  stockUnit: string
  fromStockQty: number | null
}

export interface InvDocInitialDraft {
  fromWarehouseId: string
  items: StockDocDraftItem[]
}

export type StockDocDraftResult =
  | { ok: true; draft: InvDocInitialDraft }
  | { ok: false; message: string }

/** 按已勾选行的仓库类型给出可用入口；跨仓库类型时全列出来，点击时统一提示"只能同一个仓" */
export function availableStockDocTypes(rows: readonly Pick<StockRow, 'warehouseType'>[]): StockDocDraftType[] {
  if (!rows.length) return []
  const types = new Set(rows.map((r) => r.warehouseType))
  const list: StockDocDraftType[] = []
  if (types.has('MATERIAL') || types.has('FACTORY')) list.push('TRANSFER')
  if (types.has('MATERIAL')) list.push('OTHER_OUT')
  if (types.has('FACTORY')) list.push('RETURN_IN')
  return list
}

/** 校验勾选行是否能发起指定类型的手工出入库单：必须同一个仓且仓库类型符合单据要求 */
export function prepareStockDocDraft(
  rows: readonly Pick<StockRow, 'warehouseId' | 'warehouseType' | 'materialSkuId' | 'skuCode' | 'materialName' | 'colorName' | 'spec' | 'stockUnit' | 'qty'>[],
  docType: StockDocDraftType,
): StockDocDraftResult {
  if (!rows.length) return { ok: false, message: '先勾选物料' }
  const first = rows[0]!
  if (rows.some((r) => r.warehouseId !== first.warehouseId)) {
    return { ok: false, message: '只能同一个仓' }
  }
  if (docType === 'OTHER_OUT' && first.warehouseType !== 'MATERIAL') {
    return { ok: false, message: '其他出库只能从物料仓出' }
  }
  if (docType === 'RETURN_IN' && first.warehouseType !== 'FACTORY') {
    return { ok: false, message: '退料入库只能从工厂仓退' }
  }
  if (docType === 'TRANSFER' && first.warehouseType !== 'MATERIAL' && first.warehouseType !== 'FACTORY') {
    return { ok: false, message: '当前仓库不支持调拨' }
  }

  const seen = new Set<string>()
  const items: StockDocDraftItem[] = []
  for (const r of rows) {
    if (seen.has(r.materialSkuId)) continue
    seen.add(r.materialSkuId)
    items.push({
      materialSkuId: r.materialSkuId,
      skuCode: r.skuCode,
      materialName: r.materialName,
      colorName: r.colorName,
      spec: r.spec,
      stockUnit: r.stockUnit,
      fromStockQty: r.qty,
    })
  }
  return { ok: true, draft: { fromWarehouseId: first.warehouseId, items } }
}

export type StockWhTypeFilter = '' | 'MATERIAL' | 'FACTORY'

export interface StockDetailDrill {
  keyword: string
  whType: StockWhTypeFilter
  warehouseId: string | undefined
  includeZero: boolean
}

export interface StockLogDrill {
  keyword: string
  warehouseId: string | undefined
  dateRange: [string, string] | null
}

/** 按物料汇总行钻取到明细或日志 */
export function buildSummaryDrill(
  row: Pick<StockSummaryRow, 'skuCode'>,
  target: 'detail',
  includeZero: boolean,
): StockDetailDrill
export function buildSummaryDrill(
  row: Pick<StockSummaryRow, 'skuCode'>,
  target: 'logs',
  includeZero?: boolean,
): StockLogDrill
export function buildSummaryDrill(
  row: Pick<StockSummaryRow, 'skuCode'>,
  target: 'detail' | 'logs',
  includeZero = false,
): StockDetailDrill | StockLogDrill {
  if (target === 'detail') {
    return { keyword: row.skuCode, whType: '', warehouseId: undefined, includeZero }
  }
  return { keyword: row.skuCode, warehouseId: undefined, dateRange: null }
}

/** 进销存行钻取到明细或日志（保留原仓库类型 / 仓库 / 期间） */
export function buildMovementDrill(
  row: Pick<StockMovementRow, 'skuCode'>,
  target: 'detail',
  filter: { whType: StockWhTypeFilter; warehouseId?: string; period: [string, string] },
): StockDetailDrill
export function buildMovementDrill(
  row: Pick<StockMovementRow, 'skuCode'>,
  target: 'logs',
  filter: { whType: StockWhTypeFilter; warehouseId?: string; period: [string, string] },
): StockLogDrill
export function buildMovementDrill(
  row: Pick<StockMovementRow, 'skuCode'>,
  target: 'detail' | 'logs',
  filter: { whType: StockWhTypeFilter; warehouseId?: string; period: [string, string] },
): StockDetailDrill | StockLogDrill {
  if (target === 'detail') {
    return {
      keyword: row.skuCode,
      whType: filter.whType,
      warehouseId: filter.warehouseId,
      includeZero: true,
    }
  }
  return {
    keyword: row.skuCode,
    warehouseId: filter.warehouseId,
    dateRange: [filter.period[0], filter.period[1]],
  }
}
