import assert from 'node:assert/strict'
import test from 'node:test'
import { reactive } from 'vue'
import {
  applyColorSwapToRow,
  colorCellDisplay,
  colorColumnSpan,
  formatMixedColorTooltip,
  isMergedColorRow,
  materialColorOptions,
  splitRowByStyleColor,
} from '../src/views/style/style/bomColorway.ts'
import { applySpecSwapToRow } from '../src/views/style/style/bomTable.ts'

const STYLE_COLORS = [
  { id: 'sc-kq', code: 'KQ', name: '卡其', hex: '#b59a6d' },
  { id: 'sc-bk', code: 'BK', name: '藏青黑', hex: '#2b3140' },
  { id: 'sc-gr', code: 'GR', name: '烟灰', hex: '#8d8f91' },
]

const SIZES = ['28', '29', '30', '31']

function makeBomSku(overrides = {}) {
  return {
    colorId: null,
    colorCode: null,
    colorName: null,
    colorHex: null,
    sizeCode: null,
    materialSkuId: 'sku-1',
    skuCode: 'SKU-1',
    skuColorId: 'mc-bk',
    skuColorName: '黑色',
    skuColorHex: '#1f1f1f',
    skuSpec: '16.5cm',
    skuStatus: 1,
    refPrice: null,
    image: null,
    ...overrides,
  }
}

function makeMatSku(overrides = {}) {
  return {
    id: 'sku-1',
    code: 'SKU-1',
    colorId: 'mc-bk',
    colorCode: 'BK',
    colorName: '黑色',
    colorHex: '#1f1f1f',
    spec: '16.5cm',
    status: 1,
    ...overrides,
  }
}

function makeRow(overrides = {}) {
  return {
    id: 'row-1',
    seq: 1,
    part: 'FLY',
    materialId: 'mat-1',
    materialCode: 'Z01',
    materialName: 'YKK 3# 树脂拉链',
    materialType: 'TRIM',
    materialStatus: 1,
    skuMode: 'FIXED',
    usageMode: 'UNIFORM',
    usageQty: 1,
    sizeUsages: {},
    unit: 'PCS',
    lossPct: 2,
    source: 'PURCHASE',
    supplierId: 'sup-1',
    supplierName: '示例拉链厂',
    refPrice: 1.2,
    priceSourceId: null,
    priceTaxIncluded: true,
    priceFreightIncluded: true,
    remark: null,
    skus: [],
    unitCost: null,
    image: null,
    ...overrides,
  }
}

// ---------- 1. 合并判断与 span-method ----------

test('isMergedColorRow / colorColumnSpan：固定与随尺码合并，按 columnKey 跨列不受勾选列影响', () => {
  assert.equal(isMergedColorRow({ skuMode: 'FIXED' }), true)
  assert.equal(isMergedColorRow({ skuMode: 'BY_SIZE' }), true)
  assert.equal(isMergedColorRow({ skuMode: 'BY_COLOR' }), false)
  assert.equal(isMergedColorRow({ skuMode: 'BY_COLOR_SIZE' }), false)

  // 合成行：首色列 [1, N]，其余色列 [0, 0]，非色列 [1, 1]
  assert.deepEqual(colorColumnSpan({ skuMode: 'FIXED' }, 'color-sc-kq', STYLE_COLORS), [1, 3])
  assert.deepEqual(colorColumnSpan({ skuMode: 'FIXED' }, 'color-sc-bk', STYLE_COLORS), [0, 0])
  assert.deepEqual(colorColumnSpan({ skuMode: 'BY_SIZE' }, 'color-sc-gr', STYLE_COLORS), [0, 0])
  assert.deepEqual(colorColumnSpan({ skuMode: 'FIXED' }, undefined, STYLE_COLORS), [1, 1])
  assert.deepEqual(colorColumnSpan({ skuMode: 'FIXED' }, 'spec', STYLE_COLORS), [1, 1])

  // 非合成行：各色列均为 [1, 1]
  assert.deepEqual(colorColumnSpan({ skuMode: 'BY_COLOR' }, 'color-sc-kq', STYLE_COLORS), [1, 1])
  assert.deepEqual(colorColumnSpan({ skuMode: 'BY_COLOR_SIZE' }, 'color-sc-bk', STYLE_COLORS), [1, 1])

  // 款式无颜色时不合并
  assert.deepEqual(colorColumnSpan({ skuMode: 'FIXED' }, 'color-sc-kq', []), [1, 1])
})

// ---------- 2. 格子显示 ----------

test('colorCellDisplay：颜色去重、老草稿无 skuColorId 兜底、各码不同、没配、缺码、停用标红', () => {
  // 固定行
  const fixedDisp = colorCellDisplay(
    makeRow({
      skuMode: 'FIXED',
      skus: [makeBomSku({ skuColorId: 'mc-wh', skuColorName: '本白', skuColorHex: '#f4f1e8' })],
    }),
    null,
    SIZES,
  )
  assert.equal(fixedDisp.kind, 'color')
  assert.deepEqual(fixedDisp.colors, [{ key: 'mc-wh', name: '本白', hex: '#f4f1e8' }])
  assert.deepEqual(fixedDisp.missingSizes, [])
  assert.equal(fixedDisp.hasDisabled, false)

  // 老草稿没有 skuColorId / skuColorHex：按 skuColorName 去重，hex 为 null（不画色块）
  const legacyDisp = colorCellDisplay(
    makeRow({
      skuMode: 'BY_SIZE',
      skus: [
        makeBomSku({ sizeCode: '28', skuColorId: undefined, skuColorHex: undefined, skuColorName: '黑色' }),
        makeBomSku({ sizeCode: '29', skuColorId: undefined, skuColorHex: undefined, skuColorName: '黑色' }),
      ],
    }),
    null,
    ['28', '29'],
  )
  assert.equal(legacyDisp.kind, 'color')
  assert.deepEqual(legacyDisp.colors, [{ key: '黑色', name: '黑色', hex: null }])

  // 随款色：有配 / 没配
  const byColorRow = makeRow({
    skuMode: 'BY_COLOR',
    skus: [makeBomSku({ colorId: 'sc-kq', skuColorId: 'mc-kq', skuColorName: '卡其', skuColorHex: '#b59a6d', skuStatus: 0 })],
  })
  const hitDisp = colorCellDisplay(byColorRow, 'sc-kq', SIZES)
  assert.equal(hitDisp.kind, 'color')
  assert.equal(hitDisp.hasDisabled, true)
  const missDisp = colorCellDisplay(byColorRow, 'sc-bk', SIZES)
  assert.equal(missDisp.kind, 'missing')
  assert.deepEqual(missDisp.colors, [])

  // 随款色和尺码：各码不同 + 缺码 + 悬停文案
  const mixedRow = makeRow({
    skuMode: 'BY_COLOR_SIZE',
    skus: [
      makeBomSku({ colorId: 'sc-bk', sizeCode: '28', skuColorId: 'mc-bk', skuColorName: '黑色', skuColorHex: '#1f1f1f' }),
      makeBomSku({ colorId: 'sc-bk', sizeCode: '29', skuColorId: 'mc-bk', skuColorName: '黑色', skuColorHex: '#1f1f1f' }),
      makeBomSku({ colorId: 'sc-bk', sizeCode: '30', skuColorId: 'mc-wh', skuColorName: '白色', skuColorHex: '#ffffff' }),
      // 31 没配
    ],
  })
  const mixedDisp = colorCellDisplay(mixedRow, 'sc-bk', SIZES)
  assert.equal(mixedDisp.kind, 'mixed')
  assert.deepEqual(
    mixedDisp.colors.map((c) => c.name),
    ['黑色', '白色'],
  )
  assert.deepEqual(mixedDisp.missingSizes, ['31'])
  assert.equal(formatMixedColorTooltip(mixedDisp, SIZES), '黑色：28、29；白色：30；没配：31')

  // 随款色和尺码：同色但 2 个码没配
  const partialRow = makeRow({
    skuMode: 'BY_COLOR_SIZE',
    skus: [
      makeBomSku({ colorId: 'sc-kq', sizeCode: '28', skuColorId: 'mc-kq', skuColorName: '卡其', skuColorHex: '#b59a6d' }),
      makeBomSku({ colorId: 'sc-kq', sizeCode: '29', skuColorId: 'mc-kq', skuColorName: '卡其', skuColorHex: '#b59a6d' }),
    ],
  })
  const partialDisp = colorCellDisplay(partialRow, 'sc-kq', SIZES)
  assert.equal(partialDisp.kind, 'color')
  assert.deepEqual(partialDisp.missingSizes, ['30', '31'])
})

// ---------- 3. 弹层颜色选项排序与去重 ----------

test('materialColorOptions：过滤停用与无色 SKU，按 colorId 去重，同 id / 同名 / 同色号排前', () => {
  const matSkus = [
    makeMatSku({ id: 's1', colorId: 'mc-wh', colorCode: 'WH', colorName: '白色', colorHex: '#ffffff', spec: '16.5cm', status: 1 }),
    makeMatSku({ id: 's2', colorId: 'mc-wh', colorCode: 'WH', colorName: '白色', colorHex: '#ffffff', spec: '17.5cm', status: 1 }),
    makeMatSku({ id: 's3', colorId: 'mc-dis', colorCode: 'RD', colorName: '停用红', colorHex: '#cc0000', status: 0 }),
    makeMatSku({ id: 's4', colorId: null, colorCode: null, colorName: null, colorHex: null, status: 1 }),
    makeMatSku({ id: 's5', colorId: 'mc-code', colorCode: 'bk', colorName: '深黑', colorHex: '#111111', status: 1 }),
    makeMatSku({ id: 's6', colorId: 'sc-bk', colorCode: 'BK', colorName: '藏青黑', colorHex: '#2b3140', status: 1 }),
  ]

  const opts = materialColorOptions(matSkus, STYLE_COLORS[1])
  assert.deepEqual(
    opts.map((o) => [o.colorId, o.colorName, o.matched]),
    [
      ['sc-bk', '藏青黑', true],
      ['mc-code', '深黑', true],
      ['mc-wh', '白色', false],
    ],
  )
})

// ---------- 4. 换颜色保规格 ----------

test('applyColorSwapToRow：换颜色保规格，随款色只改目标色且不自动收回', () => {
  const matSkus = [
    makeMatSku({ id: 'z-kq-16', code: 'Z-KQ-16', colorId: 'mc-kq', colorName: '卡其', colorHex: '#b59a6d', spec: '16.5cm' }),
    makeMatSku({ id: 'z-kq-17', code: 'Z-KQ-17', colorId: 'mc-kq', colorName: '卡其', colorHex: '#b59a6d', spec: '17.5cm' }),
    makeMatSku({ id: 'z-bk-16', code: 'Z-BK-16', colorId: 'mc-bk', colorName: '黑色', colorHex: '#1f1f1f', spec: '16.5cm' }),
    makeMatSku({ id: 'z-bk-17', code: 'Z-BK-17', colorId: 'mc-bk', colorName: '黑色', colorHex: '#1f1f1f', spec: '17.5cm' }),
  ]

  // BY_COLOR：藏青黑本来是黑色 16.5cm，把卡其也换成黑色 16.5cm → 保留 BY_COLOR 不自动合成一格
  const byColorRow = makeRow({
    skuMode: 'BY_COLOR',
    skus: [
      makeBomSku({ colorId: 'sc-kq', colorName: '卡其', materialSkuId: 'z-kq-16', skuColorId: 'mc-kq', skuColorName: '卡其', skuColorHex: '#b59a6d', skuSpec: '16.5cm' }),
      makeBomSku({ colorId: 'sc-bk', colorName: '藏青黑', materialSkuId: 'z-bk-16', skuColorId: 'mc-bk', skuColorName: '黑色', skuColorHex: '#1f1f1f', skuSpec: '16.5cm' }),
    ],
  })
  const res1 = applyColorSwapToRow({
    row: byColorRow,
    styleColors: STYLE_COLORS.slice(0, 2),
    sizes: SIZES,
    materialSkus: matSkus,
    target: 'sc-kq',
    materialColorId: 'mc-bk',
  })
  assert.equal(res1.ok, true)
  assert.equal(res1.skuMode, 'BY_COLOR')
  assert.equal(res1.collapsed, false)
  assert.equal(res1.updatedCount, 1)
  assert.deepEqual(
    res1.skus.map((s) => [s.colorId, s.materialSkuId, s.skuColorId, s.skuColorHex, s.skuSpec]),
    [
      ['sc-kq', 'z-bk-16', 'mc-bk', '#1f1f1f', '16.5cm'],
      ['sc-bk', 'z-bk-16', 'mc-bk', '#1f1f1f', '16.5cm'],
    ],
  )

  // BY_SIZE：每个码各自保持原规格
  const bySizeRow = makeRow({
    skuMode: 'BY_SIZE',
    skus: [
      makeBomSku({ sizeCode: '28', materialSkuId: 'z-kq-16', skuColorId: 'mc-kq', skuColorName: '卡其', skuSpec: '16.5cm' }),
      makeBomSku({ sizeCode: '29', materialSkuId: 'z-kq-17', skuColorId: 'mc-kq', skuColorName: '卡其', skuSpec: '17.5cm' }),
    ],
  })
  const res2 = applyColorSwapToRow({
    row: bySizeRow,
    styleColors: STYLE_COLORS,
    sizes: ['28', '29'],
    materialSkus: matSkus,
    target: '*',
    materialColorId: 'mc-bk',
  })
  assert.equal(res2.ok, true)
  assert.equal(res2.skuMode, 'BY_SIZE')
  assert.equal(res2.updatedCount, 2)
  assert.deepEqual(
    res2.skus.map((s) => [s.sizeCode, s.materialSkuId, s.skuSpec, s.skuColorId]),
    [
      ['28', 'z-bk-16', '16.5cm', 'mc-bk'],
      ['29', 'z-bk-17', '17.5cm', 'mc-bk'],
    ],
  )
})

// ---------- 5. 缺规格的格子不动并写进提示 ----------

test('applyColorSwapToRow：部分缺规格不动并写进提示；全缺规格不改并提示去规格列改', () => {
  const matSkus = [
    makeMatSku({ id: 'b-kq-40', colorId: 'mc-kq', colorName: '卡其', spec: '40*55' }),
    makeMatSku({ id: 'b-kq-55', colorId: 'mc-kq', colorName: '卡其', spec: '55*70' }),
    makeMatSku({ id: 'b-bk-40', colorId: 'mc-bk', colorName: '黑色', spec: '40*55' }),
    // 黑色故意缺 55*70
  ]
  const sizes = ['160/80A', '165/84A', '160/84A']
  const row = makeRow({
    skuMode: 'BY_COLOR_SIZE',
    skus: [
      makeBomSku({ colorId: 'sc-kq', sizeCode: '160/80A', materialSkuId: 'b-kq-40', skuColorId: 'mc-kq', skuColorName: '卡其', skuSpec: '40*55' }),
      makeBomSku({ colorId: 'sc-kq', sizeCode: '165/84A', materialSkuId: 'b-kq-40', skuColorId: 'mc-kq', skuColorName: '卡其', skuSpec: '40*55' }),
      makeBomSku({ colorId: 'sc-kq', sizeCode: '160/84A', materialSkuId: 'b-kq-55', skuColorId: 'mc-kq', skuColorName: '卡其', skuSpec: '55*70' }),
    ],
  })

  const partial = applyColorSwapToRow({
    row,
    styleColors: STYLE_COLORS,
    sizes,
    materialSkus: matSkus,
    target: 'sc-kq',
    materialColorId: 'mc-bk',
  })
  assert.equal(partial.ok, false)
  assert.equal(partial.updatedCount, 2)
  assert.equal(partial.message, '2 格换成黑色；160/84A 没有黑色 · 55*70，没改')
  assert.deepEqual(
    partial.skus.map((s) => [s.sizeCode, s.materialSkuId, s.skuSpec]),
    [
      ['160/80A', 'b-bk-40', '40*55'],
      ['165/84A', 'b-bk-40', '40*55'],
      ['160/84A', 'b-kq-55', '55*70'],
    ],
  )

  // 一格都换不了：整行不动，提示去「规格」里改
  const btnSkus = [
    makeMatSku({ id: 'btn-kq-24', colorId: 'mc-kq', colorName: '卡其', spec: '24L' }),
    makeMatSku({ id: 'btn-bk-18', colorId: 'mc-bk', colorName: '黑色', spec: '18L' }),
  ]
  const fixedBtn = makeRow({
    skuMode: 'FIXED',
    skus: [makeBomSku({ materialSkuId: 'btn-kq-24', skuColorId: 'mc-kq', skuColorName: '卡其', skuSpec: '24L' })],
  })
  const none = applyColorSwapToRow({
    row: fixedBtn,
    styleColors: STYLE_COLORS,
    sizes: SIZES,
    materialSkus: btnSkus,
    target: '*',
    materialColorId: 'mc-bk',
  })
  assert.equal(none.ok, false)
  assert.equal(none.updatedCount, 0)
  assert.equal(none.message, '黑色没有 24L，没改；要换规格在「规格」里改')
  assert.equal(none.skus[0]?.materialSkuId, 'btn-kq-24')
})

// ---------- 6. 空格子取最多的规格 & 单启用 SKU 直接用 ----------

test('applyColorSwapToRow：空格子取同行最多的规格；该色仅一个启用 SKU 时直接用它', () => {
  const matSkus = [
    makeMatSku({ id: 's-gr-16', colorId: 'mc-gr', colorName: '灰色', colorHex: '#9a9a9a', spec: '16.5cm' }),
    makeMatSku({ id: 's-gr-17', colorId: 'mc-gr', colorName: '灰色', colorHex: '#9a9a9a', spec: '17.5cm' }),
    makeMatSku({ id: 's-rd-only', colorId: 'mc-rd', colorName: '酒红', colorHex: '#7a2026', spec: '18.5cm' }),
  ]

  // 卡其用 17.5cm、藏青黑也用 17.5cm，烟灰还没配 → 给烟灰选灰色时取最多的 17.5cm
  const byColorMissing = makeRow({
    skuMode: 'BY_COLOR',
    skus: [
      makeBomSku({ colorId: 'sc-kq', materialSkuId: 's-kq-17', skuSpec: '17.5cm' }),
      makeBomSku({ colorId: 'sc-bk', materialSkuId: 's-bk-17', skuSpec: '17.5cm' }),
    ],
  })
  const filled = applyColorSwapToRow({
    row: byColorMissing,
    styleColors: STYLE_COLORS,
    sizes: SIZES,
    materialSkus: matSkus,
    target: 'sc-gr',
    materialColorId: 'mc-gr',
  })
  assert.equal(filled.ok, true)
  assert.equal(filled.updatedCount, 1)
  assert.equal(filled.skus.find((s) => s.colorId === 'sc-gr')?.materialSkuId, 's-gr-17')

  // 酒红只有一个启用 SKU（18.5cm）→ 空格子直接用它
  const filledSingle = applyColorSwapToRow({
    row: byColorMissing,
    styleColors: STYLE_COLORS,
    sizes: SIZES,
    materialSkus: matSkus,
    target: 'sc-gr',
    materialColorId: 'mc-rd',
  })
  assert.equal(filledSingle.ok, true)
  assert.equal(filledSingle.skus.find((s) => s.colorId === 'sc-gr')?.materialSkuId, 's-rd-only')

  // BY_COLOR_SIZE 新颜色空着：同码规格优先，所有色都缺的码退到整行最多规格
  const bcsRow = makeRow({
    skuMode: 'BY_COLOR_SIZE',
    skus: [
      makeBomSku({ colorId: 'sc-kq', sizeCode: '28', materialSkuId: 's-kq-16', skuSpec: '16.5cm' }),
      makeBomSku({ colorId: 'sc-kq', sizeCode: '29', materialSkuId: 's-kq-16', skuSpec: '16.5cm' }),
      makeBomSku({ colorId: 'sc-kq', sizeCode: '30', materialSkuId: 's-kq-17', skuSpec: '17.5cm' }),
      // 31 没有任何色配过 → 整行最多的是 16.5cm (2 次 vs 1 次)
    ],
  })
  const filledBcs = applyColorSwapToRow({
    row: bcsRow,
    styleColors: STYLE_COLORS,
    sizes: SIZES,
    materialSkus: matSkus,
    target: 'sc-gr',
    materialColorId: 'mc-gr',
  })
  assert.equal(filledBcs.ok, true)
  assert.deepEqual(
    filledBcs.skus
      .filter((s) => s.colorId === 'sc-gr')
      .map((s) => [s.sizeCode, s.skuSpec]),
    [
      ['28', '16.5cm'],
      ['29', '16.5cm'],
      ['30', '17.5cm'],
      ['31', '16.5cm'],
    ],
  )
})

// ---------- 7. 各款色配不同 ----------

test('splitRowByStyleColor：固定→随款色、随尺码→随款色和尺码，保留原配料字段', () => {
  const fixed = makeRow({
    skuMode: 'FIXED',
    skus: [makeBomSku({ materialSkuId: 'm-1', skuColorId: 'mc-wh', skuColorName: '本白', skuColorHex: '#f4f1e8', refPrice: 0.45 })],
  })
  const splitFixed = splitRowByStyleColor(fixed, STYLE_COLORS)
  assert.equal(splitFixed.skuMode, 'BY_COLOR')
  assert.deepEqual(
    splitFixed.skus.map((s) => [s.colorId, s.colorName, s.materialSkuId, s.skuColorId, s.skuColorHex, s.refPrice]),
    [
      ['sc-kq', '卡其', 'm-1', 'mc-wh', '#f4f1e8', 0.45],
      ['sc-bk', '藏青黑', 'm-1', 'mc-wh', '#f4f1e8', 0.45],
      ['sc-gr', '烟灰', 'm-1', 'mc-wh', '#f4f1e8', 0.45],
    ],
  )

  const bySize = makeRow({
    skuMode: 'BY_SIZE',
    skus: [
      makeBomSku({ sizeCode: '28', materialSkuId: 'z-16', skuSpec: '16.5cm', refPrice: 1.2 }),
      makeBomSku({ sizeCode: '29', materialSkuId: 'z-17', skuSpec: '17.5cm', refPrice: 1.3 }),
    ],
  })
  const splitBySize = splitRowByStyleColor(bySize, STYLE_COLORS.slice(0, 2))
  assert.equal(splitBySize.skuMode, 'BY_COLOR_SIZE')
  assert.deepEqual(
    splitBySize.skus.map((s) => [s.colorId, s.sizeCode, s.materialSkuId, s.refPrice]),
    [
      ['sc-kq', '28', 'z-16', 1.2],
      ['sc-kq', '29', 'z-17', 1.3],
      ['sc-bk', '28', 'z-16', 1.2],
      ['sc-bk', '29', 'z-17', 1.3],
    ],
  )
})

// ---------- 8. 全部款色都用某个颜色后收回 ----------

test('applyColorSwapToRow(target="*")：全部款色换完一致时收回为 FIXED / BY_SIZE，不一致则保持分开', () => {
  const matSkus = [
    makeMatSku({ id: 'z-bk-16', colorId: 'mc-bk', colorName: '黑色', colorHex: '#1f1f1f', spec: '16.5cm' }),
    makeMatSku({ id: 'z-bk-17', colorId: 'mc-bk', colorName: '黑色', colorHex: '#1f1f1f', spec: '17.5cm' }),
    makeMatSku({ id: 'z-kq-16', colorId: 'mc-kq', colorName: '卡其', colorHex: '#b59a6d', spec: '16.5cm' }),
    makeMatSku({ id: 'z-kq-17', colorId: 'mc-kq', colorName: '卡其', colorHex: '#b59a6d', spec: '17.5cm' }),
  ]

  // BY_COLOR 两色都是 16.5cm → 全部用黑色 → 收回成 FIXED
  const byColorSameSpec = makeRow({
    skuMode: 'BY_COLOR',
    skus: [
      makeBomSku({ colorId: 'sc-kq', materialSkuId: 'z-kq-16', skuColorId: 'mc-kq', skuColorName: '卡其', skuSpec: '16.5cm' }),
      makeBomSku({ colorId: 'sc-bk', materialSkuId: 'z-bk-16', skuColorId: 'mc-bk', skuColorName: '黑色', skuSpec: '16.5cm' }),
    ],
  })
  const collapsedFixed = applyColorSwapToRow({
    row: byColorSameSpec,
    styleColors: STYLE_COLORS.slice(0, 2),
    sizes: SIZES,
    materialSkus: matSkus,
    target: '*',
    materialColorId: 'mc-bk',
  })
  assert.equal(collapsedFixed.ok, true)
  assert.equal(collapsedFixed.collapsed, true)
  assert.equal(collapsedFixed.skuMode, 'FIXED')
  assert.equal(collapsedFixed.skus.length, 1)
  assert.equal(collapsedFixed.skus[0]?.colorId, null)
  assert.equal(collapsedFixed.skus[0]?.materialSkuId, 'z-bk-16')

  // BY_COLOR 两色规格不同（16.5cm vs 17.5cm）→ 全部换黑色后 SKU 不同，不收回
  const byColorDiffSpec = makeRow({
    skuMode: 'BY_COLOR',
    skus: [
      makeBomSku({ colorId: 'sc-kq', materialSkuId: 'z-kq-16', skuColorId: 'mc-kq', skuSpec: '16.5cm' }),
      makeBomSku({ colorId: 'sc-bk', materialSkuId: 'z-kq-17', skuColorId: 'mc-kq', skuSpec: '17.5cm' }),
    ],
  })
  const stayedSplit = applyColorSwapToRow({
    row: byColorDiffSpec,
    styleColors: STYLE_COLORS.slice(0, 2),
    sizes: SIZES,
    materialSkus: matSkus,
    target: '*',
    materialColorId: 'mc-bk',
  })
  assert.equal(stayedSplit.ok, true)
  assert.equal(stayedSplit.collapsed, false)
  assert.equal(stayedSplit.skuMode, 'BY_COLOR')
  assert.deepEqual(
    stayedSplit.skus.map((s) => [s.colorId, s.materialSkuId]),
    [
      ['sc-kq', 'z-bk-16'],
      ['sc-bk', 'z-bk-17'],
    ],
  )

  // BY_COLOR_SIZE 两色各码规格一致 → 全部用黑色 → 收回成 BY_SIZE
  const bcsSame = makeRow({
    skuMode: 'BY_COLOR_SIZE',
    skus: [
      makeBomSku({ colorId: 'sc-kq', sizeCode: '28', materialSkuId: 'z-kq-16', skuColorId: 'mc-kq', skuSpec: '16.5cm' }),
      makeBomSku({ colorId: 'sc-kq', sizeCode: '29', materialSkuId: 'z-kq-17', skuColorId: 'mc-kq', skuSpec: '17.5cm' }),
      makeBomSku({ colorId: 'sc-bk', sizeCode: '28', materialSkuId: 'z-bk-16', skuColorId: 'mc-bk', skuSpec: '16.5cm' }),
      makeBomSku({ colorId: 'sc-bk', sizeCode: '29', materialSkuId: 'z-bk-17', skuColorId: 'mc-bk', skuSpec: '17.5cm' }),
    ],
  })
  const collapsedBySize = applyColorSwapToRow({
    row: bcsSame,
    styleColors: STYLE_COLORS.slice(0, 2),
    sizes: ['28', '29'],
    materialSkus: matSkus,
    target: '*',
    materialColorId: 'mc-bk',
  })
  assert.equal(collapsedBySize.ok, true)
  assert.equal(collapsedBySize.collapsed, true)
  assert.equal(collapsedBySize.skuMode, 'BY_SIZE')
  assert.deepEqual(
    collapsedBySize.skus.map((s) => [s.colorId, s.sizeCode, s.materialSkuId]),
    [
      [null, '28', 'z-bk-16'],
      [null, '29', 'z-bk-17'],
    ],
  )
})

// ---------- 9. 不分颜色的料 ----------

test('不分颜色的料：显示为 none("—")，无颜色选项，换色不改行数据', () => {
  const colorlessMatSkus = [
    makeMatSku({ id: 'bag-45', code: 'P01-45', colorId: null, colorCode: null, colorName: null, colorHex: null, spec: '40*45cm' }),
    makeMatSku({ id: 'bag-55', code: 'P01-55', colorId: null, colorCode: null, colorName: null, colorHex: null, spec: '40*55cm' }),
  ]
  const row = makeRow({
    skuMode: 'BY_SIZE',
    skus: [
      makeBomSku({ sizeCode: '28', materialSkuId: 'bag-45', skuColorId: null, skuColorName: null, skuColorHex: null, skuSpec: '40*45cm' }),
      makeBomSku({ sizeCode: '29', materialSkuId: 'bag-55', skuColorId: null, skuColorName: null, skuColorHex: null, skuSpec: '40*55cm' }),
    ],
  })

  const disp = colorCellDisplay(row, null, ['28', '29'])
  assert.equal(disp.kind, 'none')
  assert.deepEqual(disp.colors, [])
  assert.deepEqual(materialColorOptions(colorlessMatSkus, STYLE_COLORS[0]), [])

  const swap = applyColorSwapToRow({
    row,
    styleColors: STYLE_COLORS,
    sizes: ['28', '29'],
    materialSkus: colorlessMatSkus,
    target: '*',
    materialColorId: 'mc-bk',
  })
  assert.equal(swap.ok, false)
  assert.equal(swap.updatedCount, 0)
  assert.equal(swap.skus, row.skus)
})

// ---------- 10. reactive() 响应式代理与 skuColorId / skuColorHex 填充 ----------

test('reactive() 包过的行跑展示、拆分、换色、收回均不抛 DataCloneError，且换规格也填充 skuColorId / skuColorHex', () => {
  const matSkus = [
    makeMatSku({ id: 'z-kq-16', code: 'Z-KQ-16', colorId: 'mc-kq', colorName: '卡其', colorHex: '#b59a6d', spec: '16.5cm' }),
    makeMatSku({ id: 'z-kq-17', code: 'Z-KQ-17', colorId: 'mc-kq', colorName: '卡其', colorHex: '#b59a6d', spec: '17.5cm' }),
    makeMatSku({ id: 'z-bk-16', code: 'Z-BK-16', colorId: 'mc-bk', colorName: '黑色', colorHex: '#1f1f1f', spec: '16.5cm' }),
  ]
  const img = { id: 'img-1', url: '/a.jpg', thumbUrl: '/a-t.jpg', name: 'a.jpg', size: 100 }

  const reactiveFixed = reactive(
    makeRow({
      skuMode: 'FIXED',
      image: img,
      skus: [makeBomSku({ materialSkuId: 'z-kq-16', skuColorId: 'mc-kq', skuColorName: '卡其', skuColorHex: '#b59a6d', skuSpec: '16.5cm', image: img })],
    }),
  )
  assert.equal(colorCellDisplay(reactiveFixed, null, SIZES).kind, 'color')

  const split = splitRowByStyleColor(reactiveFixed, STYLE_COLORS.slice(0, 2))
  assert.equal(split.skuMode, 'BY_COLOR')
  assert.equal(split.skus.length, 2)

  const reactiveByColor = reactive(makeRow({ skuMode: 'BY_COLOR', image: img, skus: split.skus }))
  const swappedOne = applyColorSwapToRow({
    row: reactiveByColor,
    styleColors: STYLE_COLORS.slice(0, 2),
    sizes: SIZES,
    materialSkus: matSkus,
    target: 'sc-bk',
    materialColorId: 'mc-bk',
  })
  assert.equal(swappedOne.ok, true)
  assert.equal(swappedOne.skus.find((s) => s.colorId === 'sc-bk')?.skuColorHex, '#1f1f1f')

  const reactiveMixed = reactive(makeRow({ skuMode: 'BY_COLOR', image: img, skus: swappedOne.skus }))
  const collapsed = applyColorSwapToRow({
    row: reactiveMixed,
    styleColors: STYLE_COLORS.slice(0, 2),
    sizes: SIZES,
    materialSkus: matSkus,
    target: '*',
    materialColorId: 'mc-bk',
  })
  assert.equal(collapsed.collapsed, true)
  assert.equal(collapsed.skuMode, 'FIXED')
  assert.equal(collapsed.skus[0]?.skuColorId, 'mc-bk')
  assert.equal(collapsed.skus[0]?.skuColorHex, '#1f1f1f')

  // bomTable.ts 的 applySpecSwapToRow 也要填上 skuColorId / skuColorHex
  const specSwapped = applySpecSwapToRow({
    row: reactiveFixed,
    sizes: ['28', '29'],
    colors: STYLE_COLORS.slice(0, 2),
    materialSkus: matSkus,
    targetSizes: ['29'],
    targetSpec: '17.5cm',
  })
  assert.equal(specSwapped.ok, true)
  assert.equal(specSwapped.skus[1]?.skuColorId, 'mc-kq')
  assert.equal(specSwapped.skus[1]?.skuColorHex, '#b59a6d')
})
