import assert from 'node:assert/strict'
import test from 'node:test'
import { parseClipboard, parseQty, planPaste, planPasteAuto, pasteSummary, transpose } from '../src/utils/matrixPaste.ts'

// 3 色 × 4 码；白色 XL 停用，红色整行不能下，黑色没有 XL 这个 SKU
const sizes = ['S', 'M', 'L', 'XL']
const colors = [
  { id: 'bk', name: '黑色', code: 'BK' },
  { id: 'wh', name: '白色', code: 'WH' },
  { id: 'rd', name: '红色', code: 'RD' },
]
const grid = {
  sizes,
  colors,
  cellAt(r, c) {
    const color = colors[r]
    const size = sizes[c]
    if (color.id === 'rd') return { reason: '这个颜色停用了' }
    if (color.id === 'bk' && size === 'XL') return null
    if (color.id === 'wh' && size === 'XL') return { reason: '这个 SKU 已停用' }
    return { id: `${color.id}-${size}` }
  },
}

test('剪贴板：Excel 复制出来末尾带换行、Tab 隔开；只有一个值交给输入框自己粘', () => {
  assert.deepEqual(parseClipboard('10\t20\r\n30\t40\r\n'), [['10', '20'], ['30', '40']])
  assert.equal(parseClipboard('120'), null)
  assert.equal(parseClipboard('120\r\n'), null)
  assert.equal(parseClipboard(''), null)
})

test('件数：空 = 清空，"-" 当 0，千分位认，小数负数字不认', () => {
  assert.equal(parseQty(''), 0)
  assert.equal(parseQty(' - '), 0)
  assert.equal(parseQty('1,200'), 1200)
  assert.equal(parseQty('80'), 80)
  assert.equal(parseQty('1.5'), null)
  assert.equal(parseQty('-3'), null)
  assert.equal(parseQty('十'), null)
  assert.equal(parseQty('12,00'), null)
})

test('没有表头：从点的那一格往右往下对；落在停用、没有的格子上报原因，超出的数出来', () => {
  const plan = planPaste(grid, parseClipboard('1\t2\t3\n4\t5\t6\n7\t8\t9'), { r: 0, c: 1 })
  assert.deepEqual(plan.updates, { 'bk-M': 1, 'bk-L': 2, 'wh-M': 4, 'wh-L': 5 })
  assert.equal(plan.filled, 4)
  assert.deepEqual(plan.skipped, [
    '黑色 XL：没有这个 SKU',
    '白色 XL：这个 SKU 已停用',
    '红色 M：这个颜色停用了',
    '红色 L：这个颜色停用了',
    '红色 XL：这个颜色停用了',
  ])
  const outside = planPaste(grid, parseClipboard('1\t2\n3\t4'), { r: 2, c: 3 })
  assert.deepEqual(outside.skipped, ['红色 XL：这个颜色停用了', '3 格超出了表格'])
})

test('带表头：按尺码名、颜色名或编码对，和从哪一格粘无关；合计行列不要，对不上的报出来', () => {
  const text = [
    '颜色\\尺码\tm\tS\tXXL\t合计',
    'WH\t20\t10\t5\t35',
    '黑色\t1,200\t\t\t1200',
    '紫色\t3\t3\t\t6',
    '合计\t1220\t10\t5\t1241',
  ].join('\r\n')
  const plan = planPaste(grid, parseClipboard(text), { r: 2, c: 3 })
  assert.deepEqual(plan.updates, { 'wh-M': 20, 'wh-S': 10, 'bk-M': 1200, 'bk-S': 0 })
  assert.deepEqual(plan.skipped, ['款上没有这些颜色：紫色', '款上没有这些尺码：XXL'])
  assert.deepEqual(pasteSummary(plan), { ok: false, text: '粘贴了 4 格，没填进去的：款上没有这些颜色：紫色；款上没有这些尺码：XXL' })
})

test('只有颜色列、没有尺码表头：行按颜色，列从点的那一格开始', () => {
  const plan = planPaste(grid, parseClipboard('白色\t7\t8\n黑色\t9\tabc'), { r: 0, c: 0 })
  assert.deepEqual(plan.updates, { 'wh-S': 7, 'wh-M': 8, 'bk-S': 9 })
  assert.deepEqual(plan.skipped, ['黑色 M：「abc」不是整数件数'])
})

test('数字尺码（童装 110、120）也认表头，件数行不会被当成表头', () => {
  const kids = { sizes: ['110', '120', '130'], colors: [colors[0]], cellAt: (r, c) => ({ id: `k${c}` }) }
  assert.deepEqual(planPaste(kids, parseClipboard('120\t130\n5\t6'), { r: 0, c: 0 }).updates, { k1: 5, k2: 6 })
  const plain = planPaste(kids, parseClipboard('15\t16\n5\t6'), { r: 0, c: 0 })
  assert.deepEqual(plain.updates, { k0: 15, k1: 16 })
  assert.deepEqual(plain.skipped, ['2 格超出了表格'])
})

test('粘完一句话：全填进去的说几格，没填进去的最多列 5 条', () => {
  assert.deepEqual(pasteSummary({ updates: {}, filled: 30, skipped: [] }), { ok: true, text: '粘贴了 30 格' })
  const many = pasteSummary({ updates: {}, filled: 1, skipped: ['a', 'b', 'c', 'd', 'e', 'f', 'g'] })
  assert.equal(many.text, '粘贴了 1 格，没填进去的：a；b；c；d；e；等 7 条')
})

test('Excel 里行是尺码、列是颜色（裤子号型多常这样）也按名字对上', () => {
  const text = '尺码\t黑色\t白色\nS\t1\t2\nM\t3\t4\nXL\t5\t6'
  const plan = planPasteAuto(grid, parseClipboard(text), { r: 0, c: 0 })
  assert.deepEqual(plan.updates, { 'bk-S': 1, 'wh-S': 2, 'bk-M': 3, 'wh-M': 4 })
  assert.deepEqual(plan.skipped, ['黑色 XL：没有这个 SKU', '白色 XL：这个 SKU 已停用'])
  // 行是颜色的照旧
  const normal = planPasteAuto(grid, parseClipboard('\tS\tM\n黑色\t7\t8'), { r: 1, c: 2 })
  assert.deepEqual(normal.updates, { 'bk-S': 7, 'bk-M': 8 })
})

test('不带表头的照屏幕上的排法：转过来（行是尺码）时，粘贴块往下是下一个尺码', () => {
  assert.deepEqual(transpose([['1', '2'], ['3']]), [['1', '3'], ['2', '']])
  const plan = planPasteAuto(grid, parseClipboard('1\t2\n3\t4'), { r: 0, c: 0 }, true)
  assert.deepEqual(plan.updates, { 'bk-S': 1, 'wh-S': 2, 'bk-M': 3, 'wh-M': 4 })
  const flat = planPasteAuto(grid, parseClipboard('1\t2\n3\t4'), { r: 0, c: 0 }, false)
  assert.deepEqual(flat.updates, { 'bk-S': 1, 'bk-M': 2, 'wh-S': 3, 'wh-M': 4 })
})
