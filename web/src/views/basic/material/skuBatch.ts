import type { SkuForm } from '@/api/basic'
import type { MaterialSku } from '@/types/basic'

/**
 * 物料 SKU 批量改参考价 / 最小库存时拼装整体更新请求体：
 * 后端 updateSku 为全字段覆盖，必须带齐原字段避免把色号、货号、备注或另一项清掉。
 */
export function buildSkuPatchForm(
  sku: Pick<MaterialSku, 'supplierColorNo' | 'supplierItemNo' | 'price' | 'safetyStock' | 'remark'>,
  patch: Partial<Pick<SkuForm, 'price' | 'safetyStock'>>,
): SkuForm {
  return {
    supplierColorNo: sku.supplierColorNo ?? null,
    supplierItemNo: sku.supplierItemNo ?? null,
    price: 'price' in patch ? (patch.price ?? null) : (sku.price ?? null),
    safetyStock: 'safetyStock' in patch ? (patch.safetyStock ?? null) : (sku.safetyStock ?? null),
    remark: sku.remark ?? null,
  }
}
