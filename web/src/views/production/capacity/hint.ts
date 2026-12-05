import type { CapacityPreview } from '@/types/production'
import { formatDate, formatQty } from '@/utils/format'

export interface CapacityHint {
  text: string
  over: boolean
}

/** 排单、改生产单草稿的产能提示（RFC 028 §1.5）：只提示不拦，超了用琥珀色写超出多少件 */
export function formatCapacityHint(rows: CapacityPreview[], qty: number): CapacityHint | null {
  if (!rows.length) return null
  const tight = rows.reduce((a, r) => (r.free < a.free ? r : a))
  const name = tight.categoryName ? `「${tight.categoryName}」` : ''
  const until = formatDate(tight.until).slice(5)
  if (qty > tight.free) {
    return { text: `超出这家厂${name}到 ${until} 的产能 ${formatQty(qty - tight.free)} 件`, over: true }
  }
  return {
    text: `产能：这家厂${name}到 ${until} 还能排 ${formatQty(tight.free)} 件（每天 ${formatQty(tight.dailyQty)} 件）`,
    over: false,
  }
}
