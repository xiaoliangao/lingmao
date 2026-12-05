import assert from 'node:assert/strict'
import test from 'node:test'
import {
  applyRangeSelection,
  colorSizeKey,
  distinctEnabledSpecs,
  formatSpecSwapSummary,
  planSpecSwap,
} from '../src/views/style/style/bomSizeSku.ts'

const COLORS = [
  { id: 'c-red', name: '红色' },
  { id: 'c-blue', name: '蓝色' },
  { id: 'c-black', name: '黑色' },
]

test('distinctEnabledSpecs：去空、去重、只统计启用的 SKU', () => {
  const skus = [
    { id: '1', colorId: 'c-red', spec: ' 40*20 ', status: 1 },
    { id: '2', colorId: 'c-blue', spec: '40*20', status: 1 },
    { id: '3', colorId: 'c-red', spec: '40*30', status: 1 },
    { id: '4', colorId: 'c-red', spec: '50*40', status: 0 }, // 停用不计
    { id: '5', colorId: 'c-red', spec: '   ', status: 1 }, // 空规格不计
    { id: '6', colorId: 'c-red', spec: null, status: 1 },
  ]
  assert.deepEqual(distinctEnabledSpecs(skus), ['40*20', '40*30'])
})

test('planSpecSwap：同色找到，包括格子当前配了其他颜色时按当前 SKU 颜色找', () => {
  const skus = [
    { id: 'r20', colorId: 'c-red', spec: '40*20', status: 1 },
    { id: 'r30', colorId: 'c-red', spec: '40*30', status: 1 },
    { id: 'b20', colorId: 'c-blue', spec: '40*20', status: 1 },
    { id: 'b30', colorId: 'c-blue', spec: '40*30', status: 1 },
    { id: 'k20', colorId: 'c-black', spec: '40*20', status: 1 },
    { id: 'k30', colorId: 'c-black', spec: '40*30', status: 1 },
  ]
  const currentSkuIds = {
    [colorSizeKey('c-red', '170/74A')]: 'r20',
    // 蓝色这格手工配了黑色 40*20，换规格应按当前 SKU 的黑色找黑色 40*30
    [colorSizeKey('c-blue', '170/74A')]: 'k20',
  }
  const plan = planSpecSwap({
    sizes: ['170/74A'],
    colors: COLORS.slice(0, 2),
    skus,
    currentSkuIds,
    targetSpec: '40*30',
  })

  assert.deepEqual(plan.updates, {
    [colorSizeKey('c-red', '170/74A')]: 'r30',
    [colorSizeKey('c-blue', '170/74A')]: 'k30',
  })
  assert.deepEqual(plan.missing, [])
  assert.deepEqual(formatSpecSwapSummary(plan, '40*30'), {
    ok: true,
    text: '2 格换成 40*30',
  })
})

test('planSpecSwap：某个颜色没有目标规格时报出来、不改，超过 5 格截断写等 M 格', () => {
  const skus = [
    { id: 'r20', colorId: 'c-red', spec: '40*20', status: 1 },
    { id: 'r30', colorId: 'c-red', spec: '40*30', status: 1 },
    { id: 'b20', colorId: 'c-blue', spec: '40*20', status: 1 },
    // 蓝色没有 40*30
  ]
  const sizes = ['170/74A', '175/78A', '180/82A', '185/86A', '190/90A', '195/94A']
  const currentSkuIds = {}
  for (const sz of sizes) {
    currentSkuIds[colorSizeKey('c-red', sz)] = 'r20'
    currentSkuIds[colorSizeKey('c-blue', sz)] = 'b20'
  }

  const plan = planSpecSwap({
    sizes,
    colors: COLORS.slice(0, 2),
    skus,
    currentSkuIds,
    targetSpec: '40*30',
  })

  assert.equal(Object.keys(plan.updates).length, 6)
  for (const sz of sizes) {
    assert.equal(plan.updates[colorSizeKey('c-red', sz)], 'r30')
    assert.equal(plan.updates[colorSizeKey('c-blue', sz)], undefined)
  }
  assert.equal(plan.missing.length, 6)
  assert.deepEqual(plan.missing[0], {
    key: colorSizeKey('c-blue', '170/74A'),
    colorId: 'c-blue',
    colorName: '蓝色',
    sizeCode: '170/74A',
  })

  const summary6 = formatSpecSwapSummary(plan, '40*30')
  assert.equal(summary6.ok, false)
  assert.equal(
    summary6.text,
    '6 格换成 40*30；蓝色 · 170/74A、蓝色 · 175/78A、蓝色 · 180/82A、蓝色 · 185/86A、蓝色 · 190/90A 等 6 格没有这个规格，没改',
  )

  const smallPlan = planSpecSwap({
    sizes: ['170/74A'],
    colors: COLORS.slice(0, 2),
    skus,
    currentSkuIds,
    targetSpec: '40*30',
  })
  assert.deepEqual(formatSpecSwapSummary(smallPlan, '40*30'), {
    ok: false,
    text: '1 格换成 40*30；蓝色 · 170/74A 没有这个规格，没改',
  })
})

test('planSpecSwap：空格子用这一列的款色 id 匹配', () => {
  const skus = [
    { id: 'r30', colorId: 'c-red', spec: '40*30', status: 1 },
    { id: 'b20', colorId: 'c-blue', spec: '40*20', status: 1 },
  ]
  const plan = planSpecSwap({
    sizes: ['170/74A'],
    colors: COLORS.slice(0, 2),
    skus,
    currentSkuIds: {},
    targetSpec: '40*30',
  })

  assert.deepEqual(plan.updates, {
    [colorSizeKey('c-red', '170/74A')]: 'r30',
  })
  assert.deepEqual(plan.missing, [
    { key: colorSizeKey('c-blue', '170/74A'), colorId: 'c-blue', colorName: '蓝色', sizeCode: '170/74A' },
  ])
})

test('planSpecSwap：无色物料（colorId 都为空）不管已填还是空格子都找无色 SKU', () => {
  const skus = [
    { id: 'bag20', colorId: null, spec: '40*20', status: 1 },
    { id: 'bag30', colorId: null, spec: '40*30', status: 1 },
  ]
  const plan = planSpecSwap({
    sizes: ['170/74A'],
    colors: COLORS.slice(0, 2),
    skus,
    currentSkuIds: {
      [colorSizeKey('c-red', '170/74A')]: 'bag20',
      // 蓝色格子留空
    },
    targetSpec: '40*30',
  })

  assert.deepEqual(plan.updates, {
    [colorSizeKey('c-red', '170/74A')]: 'bag30',
    [colorSizeKey('c-blue', '170/74A')]: 'bag30',
  })
  assert.deepEqual(plan.missing, [])
})

test('planSpecSwap：有色物料混有无色 SKU 时，空格子不误配无色 SKU；已填无色 SKU 的格子找无色 SKU', () => {
  const skus = [
    { id: 'r30', colorId: 'c-red', spec: '40*30', status: 1 },
    { id: 'plain20', colorId: null, spec: '40*20', status: 1 },
    { id: 'plain30', colorId: null, spec: '40*30', status: 1 },
  ]
  const plan = planSpecSwap({
    sizes: ['170/74A'],
    colors: COLORS,
    skus,
    currentSkuIds: {
      [colorSizeKey('c-black', '170/74A')]: 'plain20',
    },
    targetSpec: '40*30',
  })

  assert.deepEqual(plan.updates, {
    [colorSizeKey('c-red', '170/74A')]: 'r30',
    [colorSizeKey('c-black', '170/74A')]: 'plain30',
  })
  assert.deepEqual(plan.missing, [
    { key: colorSizeKey('c-blue', '170/74A'), colorId: 'c-blue', colorName: '蓝色', sizeCode: '170/74A' },
  ])
})

test('planSpecSwap：停用的 SKU 不选，但已配停用 SKU 的格子仍按其颜色换启用 SKU', () => {
  const skus = [
    { id: 'r20-off', colorId: 'c-red', spec: '40*20', status: 0 },
    { id: 'r30-on', colorId: 'c-red', spec: '40*30', status: 1 },
    { id: 'b20-on', colorId: 'c-blue', spec: '40*20', status: 1 },
    { id: 'b30-off', colorId: 'c-blue', spec: '40*30', status: 0 },
  ]
  const plan = planSpecSwap({
    sizes: ['170/74A'],
    colors: COLORS.slice(0, 2),
    skus,
    currentSkuIds: {
      [colorSizeKey('c-red', '170/74A')]: 'r20-off',
      [colorSizeKey('c-blue', '170/74A')]: 'b20-on',
    },
    targetSpec: '40*30',
  })

  assert.deepEqual(plan.updates, {
    [colorSizeKey('c-red', '170/74A')]: 'r30-on',
  })
  assert.deepEqual(plan.missing, [
    { key: colorSizeKey('c-blue', '170/74A'), colorId: 'c-blue', colorName: '蓝色', sizeCode: '170/74A' },
  ])
})

test('formatSpecSwapSummary：全部找不到时明确提示没有该规格且没改', () => {
  const plan = {
    updates: {},
    missing: [{ key: colorSizeKey('c-red', '170/74A'), colorId: 'c-red', colorName: '红色', sizeCode: '170/74A' }],
  }
  assert.deepEqual(formatSpecSwapSummary(plan, '40*30'), {
    ok: false,
    text: '红色 · 170/74A 没有 40*30 这个规格，没改',
  })
})

test('applyRangeSelection：往下连选（勾上与去掉）', () => {
  const order = ['160', '165', '170', '175', '180', '185']
  // 先点 165
  const s1 = applyRangeSelection(order, [], '165', true, null, false)
  assert.deepEqual(s1, { selected: ['165'], anchor: '165' })

  // 按住 Shift 点 180 → 165..180 全部勾上
  const s2 = applyRangeSelection(order, s1.selected, '180', true, s1.anchor, true)
  assert.deepEqual(s2, { selected: ['165', '170', '175', '180'], anchor: '180' })

  // 先取消 170（不按 Shift），再按住 Shift 取消 180 → 170..180 全部去掉，165 保留
  const s3 = applyRangeSelection(order, s2.selected, '170', false, s2.anchor, false)
  assert.deepEqual(s3, { selected: ['165', '175', '180'], anchor: '170' })
  const s4 = applyRangeSelection(order, s3.selected, '180', false, s3.anchor, true)
  assert.deepEqual(s4, { selected: ['165'], anchor: '180' })
})

test('applyRangeSelection：往上连选（勾上与去掉）', () => {
  const order = ['160', '165', '170', '175', '180']
  // 先勾 160 和 180（最后点的是 180）
  const s1 = applyRangeSelection(order, ['160'], '180', true, '160', false)
  assert.deepEqual(s1, { selected: ['160', '180'], anchor: '180' })

  // 按住 Shift 往上点 170 → 170..180 全部勾上，160 保留
  const s2 = applyRangeSelection(order, s1.selected, '170', true, s1.anchor, true)
  assert.deepEqual(s2, { selected: ['160', '170', '175', '180'], anchor: '170' })

  // 从 180 往上按住 Shift 去掉到 170 → 170..180 全部去掉，160 保留
  const s3 = applyRangeSelection(order, s2.selected, '170', false, '180', true)
  assert.deepEqual(s3, { selected: ['160'], anchor: '170' })
})

test('applyRangeSelection：没有上一次点击或锚点失效时只改当前这一行', () => {
  const order = ['160', '165', '170', '175']
  // anchor = null 且按着 Shift → 只勾 170，锚点更新为 170
  const s1 = applyRangeSelection(order, [], '170', true, null, true)
  assert.deepEqual(s1, { selected: ['170'], anchor: '170' })

  // anchor 不在 order 中且按着 Shift → 只取消 170
  const s2 = applyRangeSelection(order, ['165', '170'], '170', false, 'OLD', true)
  assert.deepEqual(s2, { selected: ['165'], anchor: '170' })

  // target 不在 order 中 → 原样返回
  const s3 = applyRangeSelection(order, ['165'], 'UNKNOWN', true, '165', true)
  assert.deepEqual(s3, { selected: ['165'], anchor: '165' })
})
