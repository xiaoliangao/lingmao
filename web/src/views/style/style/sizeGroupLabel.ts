import type { SizeGroup } from '@/types/basic'

/**
 * 尺码组下拉的一项：名称 + 前几个尺码，多了写"等 n 个"（RFC 023 §6：原来整串尺码拼在后面，长的组一行放不下）。
 * 款式、样衣表单共用
 */
export function sizeGroupLabel(g: Pick<SizeGroup, 'name' | 'sizes'>, shown = 6): string {
  const head = g.sizes.slice(0, shown).join(' ')
  const more = g.sizes.length > shown ? ` 等 ${g.sizes.length} 个` : ''
  return head ? `${g.name}　${head}${more}` : g.name
}
