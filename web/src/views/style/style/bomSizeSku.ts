/**
 * 物料清单行按尺码批量配料与连选纯逻辑（RFC 028 #14）：
 * - 随款色和尺码表格里按"同颜色 + 目标规格"批量替换启用的物料 SKU
 * - 按尺码行的勾选支持按住 Shift 连选（往下、往上、首次无锚点）
 * 保持纯 TypeScript、不依赖 Vue / Element Plus，node --test 直接运行。
 */

export interface SizeSkuCandidate {
  id: string
  colorId: string | null
  spec: string | null
  status: number
}

export interface SizeSkuColor {
  id: string
  name: string
}

export interface SpecSwapMissing {
  key: string
  colorId: string
  colorName: string
  sizeCode: string
}

export interface SpecSwapPlan {
  /** 'CS:<colorId>:<sizeCode>' -> 匹配到的启用物料 SKU id */
  updates: Record<string, string>
  /** 没找到对应颜色+规格启用 SKU 的格子（保持原值不动） */
  missing: SpecSwapMissing[]
}

export interface RangeSelectionResult {
  selected: string[]
  anchor: string | null
}

function normColorId(id: string | null | undefined): string | null {
  return id == null || id === '' ? null : id
}

function normSpec(spec: string | null | undefined): string {
  return (spec ?? '').trim()
}

export function colorSizeKey(colorId: string, sizeCode: string): string {
  return `CS:${colorId}:${sizeCode}`
}

/** 启用的 SKU 里去空去重后的规格列表（按出现顺序） */
export function distinctEnabledSpecs(skus: readonly SizeSkuCandidate[]): string[] {
  const seen = new Set<string>()
  const specs: string[] = []
  for (const sku of skus) {
    if (sku.status !== 1) continue
    const spec = normSpec(sku.spec)
    if (!spec || seen.has(spec)) continue
    seen.add(spec)
    specs.push(spec)
  }
  return specs
}

/**
 * 随款色和尺码：对勾选的尺码 × 款色，逐格找同颜色、规格等于 targetSpec 的启用 SKU。
 * 同颜色规则：
 * 1. 格子当前已配 SKU → 取当前 SKU 的 colorId（即使为 null 也按无色匹配）
 * 2. 格子为空 → 如果启用的 SKU 全部无色（无色物料），找无色的；否则用这一列的款色 id
 * 找不到启用 SKU 的格子记录到 missing，不写入 updates。
 */
export function planSpecSwap(params: {
  sizes: readonly string[]
  colors: readonly SizeSkuColor[]
  skus: readonly SizeSkuCandidate[]
  currentSkuIds: Readonly<Record<string, string | undefined>>
  targetSpec: string
}): SpecSwapPlan {
  const target = normSpec(params.targetSpec)
  const skuById = new Map(params.skus.map((s) => [s.id, s]))
  const enabledSkus = params.skus.filter((s) => s.status === 1)
  const colorlessMaterial = enabledSkus.length > 0 && enabledSkus.every((s) => normColorId(s.colorId) === null)

  const updates: Record<string, string> = {}
  const missing: SpecSwapMissing[] = []

  for (const sizeCode of params.sizes) {
    for (const color of params.colors) {
      const key = colorSizeKey(color.id, sizeCode)
      const currentId = params.currentSkuIds[key]
      const currentSku = currentId ? skuById.get(currentId) : undefined
      const targetColorId = currentSku
        ? normColorId(currentSku.colorId)
        : colorlessMaterial
          ? null
          : normColorId(color.id)
      const hit = target
        ? enabledSkus.find((s) => normColorId(s.colorId) === targetColorId && normSpec(s.spec) === target)
        : undefined
      if (hit) {
        updates[key] = hit.id
      } else {
        missing.push({ key, colorId: color.id, colorName: color.name, sizeCode })
      }
    }
  }

  return { updates, missing }
}

/** 换规格后的提示文案：全换上只提示成功；有没找到的最多列 5 格，多的写"等 M 格" */
export function formatSpecSwapSummary(
  plan: SpecSwapPlan,
  spec: string,
  maxListed = 5,
): { ok: boolean; text: string } {
  const updated = Object.keys(plan.updates).length
  const labelSpec = normSpec(spec)
  if (!plan.missing.length) {
    return { ok: true, text: `${updated} 格换成 ${labelSpec}` }
  }
  const shown = plan.missing
    .slice(0, maxListed)
    .map((m) => `${m.colorName} · ${m.sizeCode}`)
    .join('、')
  const tail = plan.missing.length > maxListed ? ` 等 ${plan.missing.length} 格` : ' '
  if (updated === 0) {
    return { ok: false, text: `${shown}${tail}没有 ${labelSpec} 这个规格，没改` }
  }
  return { ok: false, text: `${updated} 格换成 ${labelSpec}；${shown}${tail}没有这个规格，没改` }
}

/**
 * 按住 Shift 连选计算：
 * - 非 Shift 或没有上一次点击的锚点（或锚点不在当前顺序里）：只改 target 这一项
 * - Shift 且锚点有效：从锚点到 target（含两端，支持往下和往上）全部改成 checked 状态
 * 返回按 order 排好的新选中列表，以及新的锚点（本次点击的 target）。
 */
export function applyRangeSelection(
  order: readonly string[],
  selected: readonly string[],
  target: string,
  checked: boolean,
  anchor: string | null,
  shiftKey: boolean,
): RangeSelectionResult {
  const targetIdx = order.indexOf(target)
  if (targetIdx === -1) {
    return { selected: [...selected], anchor }
  }

  const nextSet = new Set(selected)
  const anchorIdx = shiftKey && anchor != null ? order.indexOf(anchor) : -1
  if (anchorIdx !== -1) {
    const start = Math.min(anchorIdx, targetIdx)
    const end = Math.max(anchorIdx, targetIdx)
    for (let i = start; i <= end; i++) {
      const key = order[i]!
      if (checked) nextSet.add(key)
      else nextSet.delete(key)
    }
  } else if (checked) {
    nextSet.add(target)
  } else {
    nextSet.delete(target)
  }

  return {
    selected: order.filter((k) => nextSet.has(k)),
    anchor: target,
  }
}
