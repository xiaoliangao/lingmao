import type { ColorOption, MaterialGroupPickSku } from '@/types/basic'
import type { BomItem, BomSku, BomSkuMode } from '@/types/techpack'
import { colorSizeKey } from './bomSizeSku.ts'
import { cloneData, sizeRunsText } from './bomTable.ts'

/**
 * 物料清单款色一列（RFC 031 §1）纯业务逻辑：
 * - 哪些行合并成一格（固定、随尺码）及 el-table span-method 跨列计算
 * - 单格显示模型（色块+颜色名 / 各码不同 / 没配 / —，按 skuColorId 去重、老草稿按 skuColorName 兜底）
 * - 弹层里物料启用颜色去重及同款色优先排序
 * - 换颜色保规格（空格子取同行/同码最多规格或单 SKU 兜底，缺规格不动并汇总提示）
 * - 合成格拆成各款色配不同（固定→随款色、随尺码→随款色和尺码）
 * - 全部款色都用同一颜色，换完各色一致时自动收回成固定 / 随尺码
 *
 * 保持纯 TypeScript、不依赖 Vue / Element Plus，node --test 直接运行。
 * 深拷贝一律走 bomTable.ts 的 cloneData，不用 structuredClone（页面行是 Vue 响应式代理）。
 */

export type ColorCellKind = 'color' | 'mixed' | 'missing' | 'none'

export interface CellColorItem {
  /** 去重键：优先 skuColorId，老草稿无 skuColorId 时取 skuColorName */
  key: string
  name: string
  /** 色值 #RRGGBB；老草稿无 skuColorHex 时为 null，不画色块 */
  hex: string | null
}

export interface SizeColorDetail {
  sizeCode: string
  colorName: string
  disabled: boolean
}

export interface ColorCellDisplay {
  kind: ColorCellKind
  colors: CellColorItem[]
  missingSizes: string[]
  /** 格内配到的 SKU 里是否有停用的（标红） */
  hasDisabled: boolean
  /** 随尺码 / 随款色和尺码时按码记录的颜色（用于"各码不同"悬停提示） */
  sizeDetails: SizeColorDetail[]
}

export interface MaterialColorOption {
  colorId: string
  colorCode: string | null
  colorName: string
  colorHex: string | null
  /** 是否与当前款色同色（同 id / 同名 / 同色号） */
  matched: boolean
}

export interface ApplyColorSwapParams {
  row: Pick<BomItem, 'skuMode' | 'skus' | 'image'>
  styleColors: readonly ColorOption[]
  sizes: readonly string[]
  materialSkus: readonly MaterialGroupPickSku[]
  /** 款色 id（改该款色）或 '*'（合成格改全部 / 分开格点"全部款色都用 X"） */
  target: string | '*'
  materialColorId: string
}

export interface RowColorSwapResult {
  skuMode: BomSkuMode
  skus: BomSku[]
  updatedCount: number
  /** 是否由 BY_COLOR→FIXED 或 BY_COLOR_SIZE→BY_SIZE 收回成合成格 */
  collapsed: boolean
  ok: boolean
  message: string
}

function normSpec(spec: string | null | undefined): string {
  return (spec ?? '').trim()
}

function normText(value: string | null | undefined): string {
  return (value ?? '').trim()
}

/** 固定、随尺码的行颜色不随款色变，各款色列合并成一格（RFC 031 §1） */
export function isMergedColorRow(row: Pick<BomItem, 'skuMode'>): boolean {
  return row.skuMode === 'FIXED' || row.skuMode === 'BY_SIZE'
}

/**
 * el-table 的 span-method 计算：只看 columnKey（color-<id>），不依赖列序号（勾选列只在可编辑块存在）。
 * 合成行的第一个款色列跨 N 列，其余款色列 [0, 0]；非合成行或非款色列 [1, 1]。
 */
export function colorColumnSpan(
  row: Pick<BomItem, 'skuMode'>,
  columnKey: string | undefined,
  styleColors: readonly Pick<ColorOption, 'id'>[],
): [number, number] {
  if (!columnKey || !columnKey.startsWith('color-') || !styleColors.length) return [1, 1]
  if (!isMergedColorRow(row)) return [1, 1]
  return columnKey === `color-${styleColors[0]!.id}` ? [1, styleColors.length] : [0, 0]
}

/** 从一条 BomSku 提取物料颜色键（skuColorId 优先，老草稿退到 skuColorName）；不分颜色返回 null */
function skuColorOf(sku: BomSku): CellColorItem | null {
  const id = normText(sku.skuColorId)
  const name = normText(sku.skuColorName)
  if (!id && !name) return null
  return {
    key: id || name,
    name: name || sku.skuCode,
    hex: normText(sku.skuColorHex) || null,
  }
}

/**
 * 计算一格款色列应该显示什么（RFC 031 §1）：
 * - FIXED：全部配料（styleColorId 传 null）
 * - BY_COLOR：colorId === styleColorId 的配料
 * - BY_SIZE：全部配料（styleColorId 传 null），统计缺失尺码
 * - BY_COLOR_SIZE：colorId === styleColorId 的各码配料，统计该色缺失尺码
 */
export function colorCellDisplay(
  row: Pick<BomItem, 'skuMode' | 'skus'>,
  styleColorId: string | null,
  sizes: readonly string[] = [],
): ColorCellDisplay {
  const bySizeMode = row.skuMode === 'BY_SIZE' || row.skuMode === 'BY_COLOR_SIZE'
  const byColorMode = row.skuMode === 'BY_COLOR' || row.skuMode === 'BY_COLOR_SIZE'

  const matched = byColorMode
    ? (styleColorId == null ? [] : row.skus.filter((s) => s.colorId === styleColorId))
    : row.skus

  let relevant: BomSku[]
  const missingSizes: string[] = []
  const sizeDetails: SizeColorDetail[] = []

  if (bySizeMode && sizes.length > 0) {
    const bySize = new Map<string, BomSku>()
    for (const sk of matched) {
      if (sk.sizeCode != null && !bySize.has(sk.sizeCode)) bySize.set(sk.sizeCode, sk)
    }
    relevant = []
    for (const sz of sizes) {
      const hit = bySize.get(sz)
      if (hit) {
        relevant.push(hit)
        const c = skuColorOf(hit)
        sizeDetails.push({
          sizeCode: sz,
          colorName: c ? c.name : '无色',
          disabled: hit.skuStatus === 0,
        })
      } else {
        missingSizes.push(sz)
      }
    }
  } else {
    relevant = [...matched]
    if (bySizeMode) {
      for (const sk of relevant) {
        if (sk.sizeCode == null) continue
        const c = skuColorOf(sk)
        sizeDetails.push({
          sizeCode: sk.sizeCode,
          colorName: c ? c.name : '无色',
          disabled: sk.skuStatus === 0,
        })
      }
    }
  }

  if (!relevant.length) {
    return {
      kind: 'missing',
      colors: [],
      missingSizes: bySizeMode ? [...sizes] : [],
      hasDisabled: false,
      sizeDetails: [],
    }
  }

  const colorMap = new Map<string, CellColorItem>()
  let hasColorless = false
  let hasDisabled = false

  for (const sk of relevant) {
    if (sk.skuStatus === 0) hasDisabled = true
    const item = skuColorOf(sk)
    if (!item) {
      hasColorless = true
      continue
    }
    if (!colorMap.has(item.key)) {
      colorMap.set(item.key, item)
    }
  }

  const colors = [...colorMap.values()]
  if (!colors.length) {
    return {
      kind: 'none',
      colors: [],
      missingSizes,
      hasDisabled,
      sizeDetails,
    }
  }
  if (colors.length === 1 && !hasColorless) {
    return {
      kind: 'color',
      colors,
      missingSizes,
      hasDisabled,
      sizeDetails,
    }
  }
  return {
    kind: 'mixed',
    colors,
    missingSizes,
    hasDisabled,
    sizeDetails,
  }
}

/** 格式化"各码不同"的鼠标悬停提示：按颜色聚合尺码段，再附未配尺码 */
export function formatMixedColorTooltip(
  display: Pick<ColorCellDisplay, 'sizeDetails' | 'missingSizes'>,
  sizes: readonly string[] = [],
): string {
  const groups = new Map<string, string[]>()
  for (const item of display.sizeDetails) {
    const label = item.disabled ? `${item.colorName}（已停用）` : item.colorName
    const list = groups.get(label)
    if (list) list.push(item.sizeCode)
    else groups.set(label, [item.sizeCode])
  }
  const formatRuns = (picked: string[]) =>
    sizes.length
      ? sizeRunsText(sizes, picked, { maxRuns: Number.POSITIVE_INFINITY }).full
      : picked.join('、')

  const parts: string[] = []
  for (const [label, list] of groups.entries()) {
    parts.push(`${label}：${formatRuns(list)}`)
  }
  if (display.missingSizes.length) {
    parts.push(`没配：${formatRuns(display.missingSizes)}`)
  }
  return parts.join('；')
}

/**
 * 列出物料启用的颜色选项（按 colorId 去重）；
 * 传入 styleColor 时，同 id 排最前，其次同名或同色号（不区分大小写），其余保持原顺序。
 */
export function materialColorOptions(
  materialSkus: readonly MaterialGroupPickSku[],
  styleColor: Pick<ColorOption, 'id' | 'code' | 'name'> | null,
): MaterialColorOption[] {
  const seen = new Set<string>()
  const raw: { opt: MaterialColorOption; rank: number; order: number }[] = []

  const wantId = styleColor ? normText(styleColor.id) : ''
  const wantName = styleColor ? normText(styleColor.name) : ''
  const wantCode = styleColor ? normText(styleColor.code).toLowerCase() : ''

  for (const sku of materialSkus) {
    if (sku.status !== 1) continue
    const colorId = normText(sku.colorId)
    if (!colorId || seen.has(colorId)) continue
    seen.add(colorId)

    const colorCode = normText(sku.colorCode) || null
    const colorName = normText(sku.colorName) || colorCode || sku.code
    const colorHex = normText(sku.colorHex) || null

    let rank = 2
    if (styleColor) {
      if (colorId === wantId) {
        rank = 0
      } else if (
        (wantName && colorName === wantName) ||
        (wantCode && colorCode != null && colorCode.toLowerCase() === wantCode)
      ) {
        rank = 1
      }
    }

    raw.push({
      opt: { colorId, colorCode, colorName, colorHex, matched: rank < 2 },
      rank,
      order: raw.length,
    })
  }

  raw.sort((a, b) => (a.rank !== b.rank ? a.rank - b.rank : a.order - b.order))
  return raw.map((x) => x.opt)
}

/** 合成格点"各款色配不同的颜色"：固定→随款色、随尺码→随款色和尺码，每色先带上原配料 */
export function splitRowByStyleColor(
  row: Pick<BomItem, 'skuMode' | 'skus'>,
  styleColors: readonly ColorOption[],
): { skuMode: BomSkuMode; skus: BomSku[] } {
  if (row.skuMode === 'FIXED') {
    const fixed = row.skus[0]
    if (!fixed || !styleColors.length) {
      return { skuMode: 'BY_COLOR', skus: [] }
    }
    const skus = styleColors.map((color) => ({
      ...cloneData(fixed),
      colorId: color.id,
      colorCode: color.code,
      colorName: color.name,
      colorHex: color.hex,
      sizeCode: null,
    }))
    return { skuMode: 'BY_COLOR', skus }
  }

  if (row.skuMode === 'BY_SIZE') {
    if (!styleColors.length || !row.skus.length) {
      return { skuMode: 'BY_COLOR_SIZE', skus: [] }
    }
    const skus: BomSku[] = []
    for (const color of styleColors) {
      for (const sk of row.skus) {
        skus.push({
          ...cloneData(sk),
          colorId: color.id,
          colorCode: color.code,
          colorName: color.name,
          colorHex: color.hex,
        })
      }
    }
    return { skuMode: 'BY_COLOR_SIZE', skus }
  }

  return { skuMode: row.skuMode, skus: row.skus.map((s) => cloneData(s)) }
}

function buildBomSku(
  sku: MaterialGroupPickSku,
  color: ColorOption | null,
  sizeCode: string | null,
  oldImage: BomSku['image'],
): BomSku {
  return {
    colorId: color?.id ?? null,
    colorCode: color?.code ?? null,
    colorName: color?.name ?? null,
    colorHex: color?.hex ?? null,
    sizeCode,
    materialSkuId: sku.id,
    skuCode: sku.code,
    skuColorId: sku.colorId,
    skuColorName: sku.colorName,
    skuColorHex: sku.colorHex,
    skuSpec: sku.spec,
    skuStatus: sku.status === 0 ? 0 : 1,
    refPrice: null,
    image: oldImage ? cloneData(oldImage) : null,
  }
}

/** 统计一组配料中出现次数最多的规格（首次出现顺序作平局决胜）；空列表返回 null */
function mostCommonSpec(
  skus: readonly BomSku[],
  skuById: ReadonlyMap<string, MaterialGroupPickSku>,
): string | null {
  if (!skus.length) return null
  const counts = new Map<string, number>()
  for (const sk of skus) {
    const sp = normSpec(sk.skuSpec ?? skuById.get(sk.materialSkuId)?.spec)
    counts.set(sp, (counts.get(sp) ?? 0) + 1)
  }
  let bestSpec: string | null = null
  let bestCount = -1
  for (const [sp, cnt] of counts.entries()) {
    if (cnt > bestCount) {
      bestCount = cnt
      bestSpec = sp
    }
  }
  return bestSpec
}

interface MissingSlot {
  label: string
  spec: string
}

function formatColorSwapMessage(params: {
  colorLabel: string
  updatedCount: number
  missing: readonly MissingSlot[]
  collapsed: boolean
  singleSlotLabel?: string | null
  maxListed?: number
}): { ok: boolean; message: string } {
  const { colorLabel, updatedCount, missing, collapsed, singleSlotLabel } = params
  const maxListed = params.maxListed ?? 5
  const targetName = colorLabel || '目标颜色'

  if (!missing.length) {
    if (updatedCount === 0) return { ok: true, message: '' }
    if (collapsed) return { ok: true, message: `全部款色都换成${targetName}，已合成一格` }
    if (singleSlotLabel) return { ok: true, message: `${singleSlotLabel}换成${targetName}` }
    if (updatedCount === 1) return { ok: true, message: `已换成${targetName}` }
    return { ok: true, message: `${updatedCount} 格换成${targetName}` }
  }

  if (updatedCount === 0) {
    const specs: string[] = []
    const seen = new Set<string>()
    for (const m of missing) {
      if (m.spec && !seen.has(m.spec)) {
        seen.add(m.spec)
        specs.push(m.spec)
      }
    }
    if (specs.length === 1) {
      return { ok: false, message: `${targetName}没有 ${specs[0]}，没改；要换规格在「规格」里改` }
    }
    if (specs.length > 1) {
      const shown = specs.slice(0, 3).join('、')
      const suffix = specs.length > 3 ? ` 等 ${specs.length} 个规格` : ''
      return { ok: false, message: `${targetName}没有 ${shown}${suffix}，没改；要换规格在「规格」里改` }
    }
    return { ok: false, message: `没有启用的${targetName} SKU，没改` }
  }

  const shown = missing
    .slice(0, maxListed)
    .map((m) => (m.spec ? `${m.label} 没有${targetName} · ${m.spec}` : `${m.label} 没有${targetName}`))
    .join('、')
  const tail = missing.length > maxListed ? ` 等 ${missing.length} 格没改` : '，没改'
  return {
    ok: false,
    message: `${updatedCount} 格换成${targetName}；${shown}${tail}`,
  }
}

/**
 * 款色列换颜色（RFC 031 §1）：
 * - 已有配料的格子：换颜色、规格不动（找 materialColorId + 当前规格的启用 SKU；找不到不动并记入提示）
 * - 原来没配的格子：随款色和尺码优先取同行同码最多规格，否则取同行最多规格；该颜色只有一个启用 SKU 时直接用它；整行全空时取该色首个启用 SKU
 * - target === '*' 作用于 BY_COLOR / BY_COLOR_SIZE（"全部款色都用 X"）：全部换完且各款色配料完全一致时，自动收回成 FIXED / BY_SIZE
 * - 一格都没换上时保持原 skuMode 与 skus 不变
 */
export function applyColorSwapToRow(params: ApplyColorSwapParams): RowColorSwapResult {
  const { row, styleColors, sizes, materialSkus, target, materialColorId } = params
  const wantColorId = normText(materialColorId)
  if (!wantColorId) {
    return { skuMode: row.skuMode, skus: row.skus, updatedCount: 0, collapsed: false, ok: false, message: '' }
  }

  const skuById = new Map(materialSkus.map((s) => [s.id, s]))
  const enabledForColor = materialSkus.filter((s) => s.status === 1 && normText(s.colorId) === wantColorId)
  const colorLabel =
    normText(enabledForColor[0]?.colorName) ||
    normText(materialSkus.find((s) => normText(s.colorId) === wantColorId)?.colorName) ||
    normText(enabledForColor[0]?.colorCode) ||
    ''

  const rowFallbackSpec = mostCommonSpec(row.skus, skuById)

  // BY_COLOR_SIZE 按码统计其他颜色最常用的规格，新颜色缺码补配时优先沿用同码规格
  const specBySize = new Map<string, string>()
  if (row.skuMode === 'BY_COLOR_SIZE') {
    for (const sz of sizes) {
      const sameSizeSkus = row.skus.filter((s) => s.sizeCode === sz)
      const sp = mostCommonSpec(sameSizeSkus, skuById)
      if (sp != null) specBySize.set(sz, sp)
    }
  }

  function pickSkuForSlot(
    current: BomSku | undefined,
    sizeCode: string | null,
  ): { hit: MaterialGroupPickSku | undefined; wantSpec: string } {
    if (current) {
      const wantSpec = normSpec(current.skuSpec ?? skuById.get(current.materialSkuId)?.spec)
      const hit = enabledForColor.find((s) => normSpec(s.spec) === wantSpec)
      return { hit, wantSpec }
    }
    const preferredSpec = (sizeCode != null ? specBySize.get(sizeCode) : undefined) ?? rowFallbackSpec
    if (preferredSpec != null) {
      const bySpec = enabledForColor.find((s) => normSpec(s.spec) === preferredSpec)
      if (bySpec) return { hit: bySpec, wantSpec: preferredSpec }
    }
    if (enabledForColor.length === 1) {
      return { hit: enabledForColor[0], wantSpec: preferredSpec ?? '' }
    }
    if (preferredSpec == null && enabledForColor.length > 0) {
      return { hit: enabledForColor[0], wantSpec: '' }
    }
    return { hit: undefined, wantSpec: preferredSpec ?? '' }
  }

  // ---------- FIXED ----------
  if (row.skuMode === 'FIXED') {
    const current = row.skus[0]
    const { hit, wantSpec } = pickSkuForSlot(current, null)
    if (!hit) {
      const { ok, message } = formatColorSwapMessage({
        colorLabel,
        updatedCount: 0,
        missing: [{ label: '全部款色', spec: wantSpec }],
        collapsed: false,
      })
      return { skuMode: row.skuMode, skus: row.skus, updatedCount: 0, collapsed: false, ok, message }
    }
    const nextSku = buildBomSku(hit, null, null, current?.image ?? row.image ?? null)
    const { ok, message } = formatColorSwapMessage({
      colorLabel,
      updatedCount: 1,
      missing: [],
      collapsed: false,
    })
    return { skuMode: 'FIXED', skus: [nextSku], updatedCount: 1, collapsed: false, ok, message }
  }

  // ---------- BY_SIZE ----------
  if (row.skuMode === 'BY_SIZE') {
    const bySize = new Map<string, BomSku>()
    for (const sk of row.skus) {
      if (sk.sizeCode != null) bySize.set(sk.sizeCode, cloneData(sk))
    }
    const targetSizes = sizes.length
      ? sizes
      : row.skus.map((s) => s.sizeCode).filter((sz): sz is string => sz != null)

    let updatedCount = 0
    const missing: MissingSlot[] = []

    for (const sz of targetSizes) {
      const current = bySize.get(sz)
      const { hit, wantSpec } = pickSkuForSlot(current, sz)
      if (hit) {
        bySize.set(sz, buildBomSku(hit, null, sz, current?.image ?? row.image ?? null))
        updatedCount++
      } else {
        missing.push({ label: sz, spec: wantSpec })
      }
    }

    const { ok, message } = formatColorSwapMessage({
      colorLabel,
      updatedCount,
      missing,
      collapsed: false,
    })
    if (updatedCount === 0) {
      return { skuMode: row.skuMode, skus: row.skus, updatedCount: 0, collapsed: false, ok, message }
    }
    const nextSkus = targetSizes.map((sz) => bySize.get(sz)).filter((s): s is BomSku => s != null)
    return { skuMode: 'BY_SIZE', skus: nextSkus, updatedCount, collapsed: false, ok, message }
  }

  // ---------- BY_COLOR ----------
  if (row.skuMode === 'BY_COLOR') {
    const byColor = new Map<string, BomSku>()
    for (const sk of row.skus) {
      if (sk.colorId != null) byColor.set(sk.colorId, cloneData(sk))
    }
    const targetColors =
      target === '*'
        ? [...styleColors]
        : styleColors.filter((c) => c.id === target)

    if (!targetColors.length) {
      return { skuMode: row.skuMode, skus: row.skus, updatedCount: 0, collapsed: false, ok: false, message: '' }
    }

    let updatedCount = 0
    const missing: MissingSlot[] = []

    for (const color of targetColors) {
      const current = byColor.get(color.id)
      const { hit, wantSpec } = pickSkuForSlot(current, null)
      if (hit) {
        byColor.set(color.id, buildBomSku(hit, color, null, current?.image ?? row.image ?? null))
        updatedCount++
      } else {
        missing.push({ label: color.name, spec: wantSpec })
      }
    }

    const canCollapse =
      target === '*' &&
      !missing.length &&
      styleColors.length > 0 &&
      styleColors.every((c) => byColor.has(c.id)) &&
      new Set(styleColors.map((c) => byColor.get(c.id)!.materialSkuId)).size === 1

    const { ok, message } = formatColorSwapMessage({
      colorLabel,
      updatedCount,
      missing,
      collapsed: canCollapse,
      singleSlotLabel: target !== '*' ? targetColors[0]!.name : null,
    })

    if (updatedCount === 0 && !canCollapse) {
      return { skuMode: row.skuMode, skus: row.skus, updatedCount: 0, collapsed: false, ok, message }
    }

    if (canCollapse) {
      const sample = byColor.get(styleColors[0]!.id)!
      const fixedSku: BomSku = {
        ...cloneData(sample),
        colorId: null,
        colorCode: null,
        colorName: null,
        colorHex: null,
        sizeCode: null,
      }
      return { skuMode: 'FIXED', skus: [fixedSku], updatedCount, collapsed: true, ok, message }
    }

    const nextSkus = styleColors.map((c) => byColor.get(c.id)).filter((s): s is BomSku => s != null)
    return { skuMode: 'BY_COLOR', skus: nextSkus, updatedCount, collapsed: false, ok, message }
  }

  // ---------- BY_COLOR_SIZE ----------
  const byPair = new Map<string, BomSku>()
  for (const sk of row.skus) {
    if (sk.colorId != null && sk.sizeCode != null) {
      byPair.set(colorSizeKey(sk.colorId, sk.sizeCode), cloneData(sk))
    }
  }
  const targetColors =
    target === '*'
      ? [...styleColors]
      : styleColors.filter((c) => c.id === target)

  if (!targetColors.length || !sizes.length) {
    return { skuMode: row.skuMode, skus: row.skus, updatedCount: 0, collapsed: false, ok: false, message: '' }
  }

  let updatedCount = 0
  const missing: MissingSlot[] = []

  for (const color of targetColors) {
    for (const sz of sizes) {
      const key = colorSizeKey(color.id, sz)
      const current = byPair.get(key)
      const { hit, wantSpec } = pickSkuForSlot(current, sz)
      if (hit) {
        byPair.set(key, buildBomSku(hit, color, sz, current?.image ?? row.image ?? null))
        updatedCount++
      } else {
        missing.push({
          label: target === '*' ? `${color.name} · ${sz}` : sz,
          spec: wantSpec,
        })
      }
    }
  }

  const canCollapse = (() => {
    if (target !== '*' || missing.length > 0 || !styleColors.length || !sizes.length) return false
    let hasAny = false
    for (const sz of sizes) {
      const firstId = byPair.get(colorSizeKey(styleColors[0]!.id, sz))?.materialSkuId ?? null
      if (firstId != null) hasAny = true
      for (let i = 1; i < styleColors.length; i++) {
        const otherId = byPair.get(colorSizeKey(styleColors[i]!.id, sz))?.materialSkuId ?? null
        if (otherId !== firstId) return false
      }
    }
    return hasAny
  })()

  const { ok, message } = formatColorSwapMessage({
    colorLabel,
    updatedCount,
    missing,
    collapsed: canCollapse,
  })

  if (updatedCount === 0 && !canCollapse) {
    return { skuMode: row.skuMode, skus: row.skus, updatedCount: 0, collapsed: false, ok, message }
  }

  if (canCollapse) {
    const collapsedSkus: BomSku[] = []
    for (const sz of sizes) {
      const sample = byPair.get(colorSizeKey(styleColors[0]!.id, sz))
      if (!sample) continue
      collapsedSkus.push({
        ...cloneData(sample),
        colorId: null,
        colorCode: null,
        colorName: null,
        colorHex: null,
        sizeCode: sz,
      })
    }
    return { skuMode: 'BY_SIZE', skus: collapsedSkus, updatedCount, collapsed: true, ok, message }
  }

  const nextSkus: BomSku[] = []
  for (const c of styleColors) {
    for (const sz of sizes) {
      const hit = byPair.get(colorSizeKey(c.id, sz))
      if (hit) nextSkus.push(hit)
    }
  }
  return { skuMode: 'BY_COLOR_SIZE', skus: nextSkus, updatedCount, collapsed: false, ok, message }
}

/** 换色弹层超过 8 个颜色时按颜色名或色号过滤（大小写不敏感） */
export function filterMaterialColorOptions(
  options: readonly MaterialColorOption[],
  keyword: string,
): MaterialColorOption[] {
  const q = keyword.trim().toLowerCase()
  if (!q) return [...options]
  return options.filter(
    (opt) =>
      opt.colorName.toLowerCase().includes(q) ||
      (opt.colorCode ? opt.colorCode.toLowerCase().includes(q) : false),
  )
}
