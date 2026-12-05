/**
 * 颜色 × 尺码矩阵粘贴 Excel（RFC 025 §1）：SkuMatrix 用，单独放这里好测。
 *
 *   const rows = parseClipboard(text)          // null = 只是一个值，让输入框照常粘
 *   const plan = planPasteAuto(grid, rows, { r, c }, transposed)  // r 第几个颜色、c 第几个尺码；transposed = 屏幕上行是尺码
 *   plan.updates：{ 格子 id: 件数 }（0 = 清空）；plan.filled：填了几格；plan.skipped：没填进去的，一句一条
 *
 * - 第一行有这个款的尺码名 → 按尺码名对列；第一列有颜色名称或编码 → 按颜色对行；这时从哪一格粘都一样
 * - 没有表头 → 从点的那一格开始往右、往下一格对一格（照屏幕上的排法）
 * - Excel 里行是颜色还是尺码都行：两种都试，带表头的取对上名字、填进去多的那种
 * - "合计""小计"这种行、列不要；空格子 = 清空；"-" 当 0（Excel 会计格式的 0）；1,200 认；小数、负数、字不填
 */

export interface PasteColor {
  id: string
  name: string
  code?: string | null
}

/** 某一格：能填给格子 id；不能填给原因；没有 SKU 给 null */
export type PasteCell = { id: string } | { reason: string } | null

export interface PasteGrid {
  sizes: string[]
  colors: PasteColor[]
  cellAt: (colorIndex: number, sizeIndex: number) => PasteCell
}

export interface PastePlan {
  updates: Record<string, number>
  filled: number
  skipped: string[]
  /** 按表头（尺码名、颜色名）对的，不是按位置 */
  byName: boolean
}

const TOTAL = /^(合计|小计|总计|共计|total|sum)$/i
const MAX_QTY = 9_999_999

const norm = (text: string) => text.trim().replace(/\s+/g, '').toUpperCase()

/** 剪贴板的字 → 几行几格；只有一个值（复制的是单个格子、一个数）返回 null */
export function parseClipboard(text: string): string[][] | null {
  const lines = text.replace(/\r\n?/g, '\n').split('\n')
  while (lines.length && lines[lines.length - 1]!.trim() === '') lines.pop()
  if (!lines.length) return null
  const rows = lines.map((line) => line.split('\t').map((cell) => cell.trim().replace(/^"(.*)"$/s, '$1').trim()))
  if (rows.length === 1 && rows[0]!.length === 1) return null
  return rows
}

/** 格子里的字 → 件数；'' 是清空（0）；不是非负整数返回 null */
export function parseQty(text: string): number | null {
  const value = text.trim()
  if (value === '' || value === '-' || value === '—') return 0
  const plain = /^\d{1,3}(,\d{3})+$/.test(value) ? value.replace(/,/g, '') : value
  if (!/^\d+$/.test(plain)) return null
  const qty = Number(plain)
  return qty <= MAX_QTY ? qty : null
}

/** 像标题（颜色名、"合计"、"颜色 \ 尺码"），不像一个数 */
const isLabel = (text: string) => text !== '' && !/^[-+\d.,\s—]+$/.test(text)

export function planPaste(grid: PasteGrid, rows: string[][], start: { r: number; c: number }): PastePlan {
  const sizeIndex = new Map(grid.sizes.map((size, i) => [norm(size), i]))
  const colorIndex = new Map<string, number>()
  grid.colors.forEach((color, i) => {
    if (color.code) colorIndex.set(norm(color.code), i)
    colorIndex.set(norm(color.name), i)
  })

  // 表头：至少对上 min(2, 尺码数) 个尺码，别的格子是标题不是数（数字尺码 110、120 也认，但不能混着件数）
  const first = rows[0] ?? []
  const sizeHits = first.filter((cell) => sizeIndex.has(norm(cell))).length
  const header = sizeHits > 0 && sizeHits >= Math.min(2, grid.sizes.length)
    && first.every((cell) => cell === '' || sizeIndex.has(norm(cell)) || isLabel(cell))
  const body = header ? rows.slice(1) : rows

  // 颜色列：第一列是颜色（名称、编码）或别的标题，不是数；对不上的颜色报出来
  const firstCol = body.map((row) => row[0] ?? '')
  const isColorish = (cell: string) => colorIndex.has(norm(cell)) || isLabel(cell)
  const colorCol = firstCol.some(isColorish) && firstCol.every((cell) => cell === '' || isColorish(cell))
  const offset = colorCol ? 1 : 0

  /** 第几列（粘贴块里的，去掉颜色列以后）对哪个尺码：-1 不要（合计、对不上） */
  const width = Math.max(0, ...body.map((row) => row.length - offset))
  const columns: number[] = []
  const unknownSizes: string[] = []
  for (let j = 0; j < width; j++) {
    if (header) {
      const label = first[j + offset] ?? ''
      const hit = sizeIndex.get(norm(label))
      if (hit === undefined && label && !TOTAL.test(label.trim())) unknownSizes.push(label)
      columns.push(hit ?? -1)
    } else {
      columns.push(start.c + j)
    }
  }

  const updates: Record<string, number> = {}
  const skipped: string[] = []
  const unknownColors: string[] = []
  let outside = 0
  let filled = 0

  body.forEach((row, i) => {
    let r: number
    if (colorCol) {
      const label = row[0] ?? ''
      if (label === '' || TOTAL.test(label.trim())) return
      const hit = colorIndex.get(norm(label))
      if (hit === undefined) { unknownColors.push(label); return }
      r = hit
    } else {
      r = start.r + i
    }
    columns.forEach((c, j) => {
      const text = row[j + offset] ?? ''
      if (c < 0) return
      if (r >= grid.colors.length || c >= grid.sizes.length) { if (text !== '') outside++; return }
      const where = `${grid.colors[r]!.name} ${grid.sizes[c]}`
      const cell = grid.cellAt(r, c)
      if (cell === null || 'reason' in cell) {
        if (text !== '' && parseQty(text) !== 0) skipped.push(`${where}：${cell ? cell.reason : '没有这个 SKU'}`)
        return
      }
      const qty = parseQty(text)
      if (qty === null) { skipped.push(`${where}：「${text}」不是整数件数`); return }
      updates[cell.id] = qty
      filled++
    })
  })

  if (unknownColors.length) skipped.push(`款上没有这些颜色：${unknownColors.join('、')}`)
  if (unknownSizes.length) skipped.push(`款上没有这些尺码：${unknownSizes.join('、')}`)
  if (outside) skipped.push(`${outside} 格超出了表格`)
  return { updates, filled, skipped, byName: header || colorCol }
}

/** 行列互换 */
export function transpose(rows: string[][]): string[][] {
  const width = Math.max(0, ...rows.map((row) => row.length))
  return Array.from({ length: width }, (_, j) => rows.map((row) => row[j] ?? ''))
}

/**
 * 粘贴块的行是颜色还是尺码：两种都算一遍，按表头对上名字的取填进去多的（一样多取没填进去少的）；
 * 都没表头的照屏幕上的排法（transposed = 屏幕上行是尺码，粘贴块的行也当尺码）
 */
export function planPasteAuto(grid: PasteGrid, rows: string[][], start: { r: number; c: number }, transposed = false): PastePlan {
  const asIs = planPaste(grid, rows, start)
  const turned = planPaste(grid, transpose(rows), start)
  const [screen, other] = transposed ? [turned, asIs] : [asIs, turned]
  const named = [screen, other].filter((plan) => plan.byName)
  if (!named.length) return screen
  return named.reduce((best, plan) =>
    plan.filled > best.filled || (plan.filled === best.filled && plan.skipped.length < best.skipped.length) ? plan : best)
}

/** 粘完说一句：没填进去的最多列 5 条 */
export function pasteSummary(plan: PastePlan): { ok: boolean; text: string } {
  if (!plan.skipped.length) return { ok: true, text: `粘贴了 ${plan.filled} 格` }
  const shown = plan.skipped.slice(0, 5).join('；')
  const more = plan.skipped.length > 5 ? `；等 ${plan.skipped.length} 条` : ''
  return { ok: false, text: `粘贴了 ${plan.filled} 格，没填进去的：${shown}${more}` }
}
