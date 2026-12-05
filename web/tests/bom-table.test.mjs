import assert from 'node:assert/strict'
import test from 'node:test'
import { reactive } from 'vue'
import {
  applySpecSwapToRow,
  bomCostSummary,
  centsToYuan,
  copyRowsFromPack,
  displayRefPrice,
  formatFillDownMessage,
  pickDefaultCopyPackId,
  planFillDown,
  pushRecentStyle,
  rowCostCents,
  sizeRunsText,
  specSegments,
  splitColorSkusBySize,
  splitSkusBySize,
  sumRowsCostCents,
  validateInlineNumber,
} from '../src/views/style/style/bomTable.ts'

const SIZES = ['28', '29', '30', '31', '32', '33', '34', '36']

const MODEL_SIZES_34 = [
  '160/66A', '160/68A', '160/70A', '160/72A', '165/68A', '165/70A', '165/72A', '165/74A',
  '165/76A', '170/72A', '170/74A', '170/76A', '170/78A', '170/80A', '175/76A', '175/78A',
  '175/80A', '175/82A', '175/84A', '180/80A', '180/82A', '180/84A', '180/86A', '180/88A',
  '185/84A', '185/86A', '185/88A', '185/90A', '185/92A', '190/88A', '190/90A', '190/92A',
  '190/94A', '190/96A',
]

function makeSku(overrides = {}) {
  return {
    colorId: null,
    colorCode: null,
    colorName: null,
    colorHex: null,
    sizeCode: null,
    materialSkuId: 'sku-1',
    skuCode: 'SKU-1',
    skuColorName: '黑色',
    skuSpec: '16.5cm',
    skuStatus: 1,
    refPrice: null,
    image: null,
    ...overrides,
  }
}

function makeRow(overrides = {}) {
  return {
    id: 'row-1',
    seq: 1,
    part: 'MAIN',
    materialId: 'mat-1',
    materialCode: 'F01',
    materialName: '精梳斜纹棉布',
    materialType: 'FABRIC',
    materialStatus: 1,
    skuMode: 'FIXED',
    usageMode: 'UNIFORM',
    usageQty: 1,
    sizeUsages: {},
    unit: 'M',
    lossPct: 0,
    source: 'PURCHASE',
    supplierId: 'sup-1',
    supplierName: '示例厂',
    refPrice: 10,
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

// ---------- 1. sizeRunsText ----------

test('sizeRunsText：连续 3 个以上压成首–尾，2 个码写 a、b，乱序按 sizes 排', () => {
  assert.deepEqual(sizeRunsText(SIZES, ['30', '28', '29', '29']), {
    text: '28–30',
    full: '28–30',
    count: 3,
    truncated: false,
  })
  assert.deepEqual(sizeRunsText(SIZES, ['36', '34']), {
    text: '34、36',
    full: '34、36',
    count: 2,
    truncated: false,
  })
  assert.deepEqual(sizeRunsText(SIZES, ['28', '29', '30', '34', '36']), {
    text: '28–30、34、36',
    full: '28–30、34、36',
    count: 5,
    truncated: false,
  })
  assert.deepEqual(sizeRunsText(SIZES, []), {
    text: '',
    full: '',
    count: 0,
    truncated: false,
  })
})

test('sizeRunsText：断开 3 截以上截断成"…等 N 个码"且全文完整', () => {
  const res = sizeRunsText(SIZES, ['28', '30', '32', '34', '36'])
  // 4 截：28 / 30 / 32 / 34、36
  assert.equal(res.truncated, true)
  assert.equal(res.count, 5)
  assert.equal(res.text, '28、30…等 5 个码')
  assert.equal(res.full, '28、30、32、34、36')
})

test('sizeRunsText：34 个号型码（160/66A…）全选压缩与多截截断', () => {
  assert.equal(MODEL_SIZES_34.length, 34)
  const all = sizeRunsText(MODEL_SIZES_34, MODEL_SIZES_34)
  assert.deepEqual(all, {
    text: '160/66A–190/96A',
    full: '160/66A–190/96A',
    count: 34,
    truncated: false,
  })

  // 4 截不连续：0..3 (4), 6..8 (3), 12..13 (2), 20..25 (6) → 共 15 个码
  const picked = [
    ...MODEL_SIZES_34.slice(0, 4),
    ...MODEL_SIZES_34.slice(6, 9),
    ...MODEL_SIZES_34.slice(12, 14),
    ...MODEL_SIZES_34.slice(20, 26),
  ]
  const res = sizeRunsText(MODEL_SIZES_34, picked)
  assert.equal(res.truncated, true)
  assert.equal(res.count, 15)
  assert.equal(res.text, '160/66A–160/72A、165/72A–165/76A…等 15 个码')
  assert.equal(res.full, '160/66A–160/72A、165/72A–165/76A、170/78A、170/80A、180/82A–185/86A')
})

// ---------- 2. specSegments ----------

test('specSegments：固定和随款色写去重后的规格或"—"，不画刻度', () => {
  const fixed = specSegments(makeRow({ skuMode: 'FIXED', skus: [makeSku({ skuSpec: '150cm' })] }), SIZES)
  assert.equal(fixed.mode, 'simple')
  assert.equal(fixed.text, '150cm')
  assert.equal(fixed.ticks.length, 0)

  const byColorDiff = specSegments(
    makeRow({
      skuMode: 'BY_COLOR',
      skus: [
        makeSku({ colorId: 'c1', skuSpec: '150cm' }),
        makeSku({ colorId: 'c2', skuSpec: '160cm' }),
      ],
    }),
    SIZES,
  )
  assert.equal(byColorDiff.mode, 'simple')
  assert.equal(byColorDiff.text, '150cm / 160cm')

  const empty = specSegments(makeRow({ skuMode: 'FIXED', skus: [makeSku({ skuSpec: null })] }), SIZES)
  assert.equal(empty.mode, 'simple')
  assert.equal(empty.text, '—')
  assert.equal(empty.kind, 'none')
})

test('specSegments：随尺码三段，返回分段和每码一格刻度；只有一段时不画刻度', () => {
  const row = makeRow({
    skuMode: 'BY_SIZE',
    skus: [
      makeSku({ sizeCode: '28', skuSpec: '16.5cm' }),
      makeSku({ sizeCode: '29', skuSpec: '16.5cm' }),
      makeSku({ sizeCode: '30', skuSpec: '16.5cm' }),
      makeSku({ sizeCode: '31', skuSpec: '17.5cm' }),
      makeSku({ sizeCode: '32', skuSpec: '17.5cm' }),
      makeSku({ sizeCode: '33', skuSpec: '17.5cm' }),
      makeSku({ sizeCode: '34', skuSpec: '18.5cm' }),
      makeSku({ sizeCode: '36', skuSpec: '18.5cm' }),
    ],
  })
  const disp = specSegments(row, SIZES)
  assert.equal(disp.mode, 'segmented')
  assert.deepEqual(
    disp.segments.map((s) => [s.kind, s.label, s.runsText, s.toneIndex]),
    [
      ['spec', '16.5cm', '28–30', 0],
      ['spec', '17.5cm', '31–33', 1],
      ['spec', '18.5cm', '34、36', 2],
    ],
  )
  assert.equal(disp.ticks.length, 8)
  assert.equal(disp.ticks[3]?.title, '31：17.5cm')

  const singleSeg = specSegments(
    makeRow({
      skuMode: 'BY_SIZE',
      skus: SIZES.map((sz) => makeSku({ sizeCode: sz, skuSpec: '17.5cm' })),
    }),
    SIZES,
  )
  assert.equal(singleSeg.mode, 'simple')
  assert.equal(singleSeg.text, '17.5cm')
})

test('specSegments：随款色和尺码出现"各色不同"段和"没配"段', () => {
  const sizes = ['165/70A', '170/74A', '175/78A', '180/82A']
  const row = makeRow({
    skuMode: 'BY_COLOR_SIZE',
    skus: [
      // 165/70A 两色都是 40*20
      makeSku({ colorId: 'c1', sizeCode: '165/70A', skuSpec: '40*20' }),
      makeSku({ colorId: 'c2', sizeCode: '165/70A', skuSpec: '40*20' }),
      // 170/74A 两色规格不同 → 各色不同
      makeSku({ colorId: 'c1', sizeCode: '170/74A', skuSpec: '40*20' }),
      makeSku({ colorId: 'c2', sizeCode: '170/74A', skuSpec: '40*30' }),
      // 175/78A 两色都是 40*30
      makeSku({ colorId: 'c1', sizeCode: '175/78A', skuSpec: '40*30' }),
      makeSku({ colorId: 'c2', sizeCode: '175/78A', skuSpec: '40*30' }),
      // 180/82A 没配任何 SKU → 没配
    ],
  })
  const disp = specSegments(row, sizes)
  assert.equal(disp.mode, 'segmented')
  assert.deepEqual(
    disp.segments.map((s) => [s.kind, s.label, s.runsText]),
    [
      ['spec', '40*20', '165/70A'],
      ['mixed', '各色不同', '170/74A'],
      ['spec', '40*30', '175/78A'],
      ['missing', '没配', '180/82A'],
    ],
  )
  assert.equal(disp.ticks[1]?.kind, 'mixed')
  assert.equal(disp.ticks[1]?.title, '170/74A：各色不同')
  assert.equal(disp.ticks[3]?.kind, 'missing')
  assert.equal(disp.ticks[3]?.title, '180/82A：没配')
})

// ---------- 3. 成本计算（和后端 CostCalculator / Num 一致） ----------

test('rowCostCents：0.005 及浮点误差边界按 HALF_UP 四舍五入到分，每行先取分再加', () => {
  // 0.005 边界：1 * 1.00 * 0.005 = 0.005 → 0.01（HALF_UP）
  assert.equal(rowCostCents(makeRow({ usageQty: 1, lossPct: 0, refPrice: 0.005 }), 'c1', '31'), 1n)
  // 0.0049 → 0.00
  assert.equal(rowCostCents(makeRow({ usageQty: 1, lossPct: 0, refPrice: 0.0049 }), 'c1', '31'), 0n)
  // 浮点坑：0.018 * 7.5 = 0.13499999999999998，精确 0.135 → 0.14
  assert.equal(0.018 * 7.5 < 0.135, true)
  assert.equal(rowCostCents(makeRow({ usageQty: 0.018, lossPct: 0, refPrice: 7.5 }), 'c1', '31'), 14n)
  // 浮点坑：(0.29 * 0.5).toFixed(2) = '0.14'，精确 0.145 → 0.15
  assert.equal((0.29 * 0.5).toFixed(2), '0.14')
  assert.equal(rowCostCents(makeRow({ usageQty: 0.29, lossPct: 0, refPrice: 0.5 }), 'c1', '31'), 15n)
  // 含损耗边界：0.1 * (1 + 5%) * 1 = 0.105 → 0.11
  assert.equal(rowCostCents(makeRow({ usageQty: 0.1, lossPct: 5, refPrice: 1 }), 'c1', '31'), 11n)
  // 每行先到分再加：两行各 0.005 → 0.01 + 0.01 = 0.02（不是合并后再四舍五入的 0.01）
  const twoHalfCents = [
    makeRow({ id: 'a', usageQty: 1, lossPct: 0, refPrice: 0.005 }),
    makeRow({ id: 'b', usageQty: 1, lossPct: 0, refPrice: 0.005 }),
  ]
  assert.equal(sumRowsCostCents(twoHalfCents, 'c1', '31'), 2n)
  assert.equal(centsToYuan(sumRowsCostCents(twoHalfCents, 'c1', '31')), 0.02)
})

test('rowCostCents / bomCostSummary：厂购客供不算；随款色取首色、随尺码取基码；按成品采购用默认价', () => {
  const rows = [
    // 面料（FABRIC），随款色取第一个颜色 c1 的单独单价 20（不是 c2 的 30 或行上的 15）
    makeRow({
      id: 'r-fabric',
      materialType: 'FABRIC',
      skuMode: 'BY_COLOR',
      usageQty: 1.5,
      lossPct: 3,
      refPrice: 15,
      skus: [
        makeSku({ colorId: 'c1', refPrice: 20 }),
        makeSku({ colorId: 'c2', refPrice: 30 }),
      ],
    }),
    // 里料（LINING），进面料块：0.5 * 1.02 * 4 = 2.04
    makeRow({
      id: 'r-lining',
      materialType: 'LINING',
      usageQty: 0.5,
      lossPct: 2,
      refPrice: 4,
    }),
    // 辅料（TRIM），随尺码 + 分码用量：取基码 31 的用量 1.2 和基码 31 的单价 1.25；1.2 * 1.02 * 1.25 = 1.53
    makeRow({
      id: 'r-trim',
      materialType: 'TRIM',
      skuMode: 'BY_SIZE',
      usageMode: 'BY_SIZE',
      usageQty: null,
      sizeUsages: { '30': 1.0, '31': 1.2, '32': 1.4 },
      lossPct: 2,
      refPrice: 1.0,
      skus: [
        makeSku({ sizeCode: '30', refPrice: 1.2 }),
        makeSku({ sizeCode: '31', refPrice: 1.25 }),
        makeSku({ sizeCode: '32', refPrice: 1.3 }),
      ],
    }),
    // 厂购不计入
    makeRow({ id: 'r-factory', materialType: 'TRIM', source: 'FACTORY', usageQty: 2, refPrice: 5 }),
    // 客供不计入
    makeRow({ id: 'r-customer', materialType: 'FABRIC', source: 'CUSTOMER_SUPPLIED', usageQty: 2, refPrice: 50 }),
  ]

  assert.equal(rowCostCents(rows[3], 'c1', '31'), null)
  assert.equal(rowCostCents(rows[4], 'c1', '31'), null)
  // r-fabric: 1.5 * 1.03 * 20 = 30.90 → 3090n
  assert.equal(rowCostCents(rows[0], 'c1', '31'), 3090n)
  // r-lining: 0.5 * 1.02 * 4 = 2.04 → 204n
  assert.equal(rowCostCents(rows[1], 'c1', '31'), 204n)
  // r-trim: 1.2 * 1.02 * 1.25 = 1.53 → 153n
  assert.equal(rowCostCents(rows[2], 'c1', '31'), 153n)
  assert.equal(displayRefPrice(rows[2], 'c1', '31'), 1.25)

  // 按成品采购，没填 buyPrice 用 buyPriceDefault (28.5)
  const buySummary = bomCostSummary(rows, {
    firstColorId: 'c1',
    baseSize: '31',
    costReady: true,
    costMode: 'BUY',
    buyPrice: null,
    buyPriceDefault: 28.5,
    laborPrice: 99,
    costItems: [{ amount: 1.2 }, { amount: 0.3 }],
  })
  assert.equal(buySummary.fabric, 32.94)
  assert.equal(buySummary.trim, 1.53)
  assert.equal(buySummary.labor, 28.5)
  assert.equal(buySummary.other, 1.5)
  assert.equal(buySummary.total, 64.47)
  assert.equal(buySummary.includesLabor, true)

  // 按外发，没填加工费按 0 算
  const outsourceSummary = bomCostSummary(rows, {
    firstColorId: 'c1',
    baseSize: '31',
    costReady: true,
    costMode: 'OUTSOURCE',
    laborPrice: null,
    buyPriceDefault: 28.5,
    costItems: [],
  })
  assert.equal(outsourceSummary.labor, 0)
  assert.equal(outsourceSummary.total, 34.47)

  // 核价还没加载回来：labor/other 为 null，合计只算物料
  const pendingSummary = bomCostSummary(rows, {
    firstColorId: 'c1',
    baseSize: '31',
    costReady: false,
    costMode: 'OUTSOURCE',
    laborPrice: 18,
  })
  assert.equal(pendingSummary.labor, null)
  assert.equal(pendingSummary.other, null)
  assert.equal(pendingSummary.total, 34.47)
  assert.equal(pendingSummary.includesLabor, false)
})

// ---------- 4. validateInlineNumber & planFillDown ----------

test('validateInlineNumber：按对话框规则校验用量、损耗、单价', () => {
  assert.deepEqual(validateInlineNumber('1.2345', 'usage'), { ok: true, value: 1.2345 })
  assert.equal(validateInlineNumber('1.23456', 'usage').ok, false)
  assert.equal(validateInlineNumber('abc', 'usage').ok, false)
  assert.deepEqual(validateInlineNumber('', 'usage'), { ok: true, value: null })

  assert.deepEqual(validateInlineNumber('3.25', 'loss'), { ok: true, value: 3.25 })
  assert.deepEqual(validateInlineNumber('100', 'loss'), { ok: true, value: 100 })
  assert.deepEqual(validateInlineNumber('', 'loss'), { ok: true, value: 0 })
  assert.equal(validateInlineNumber('100.5', 'loss').ok, false)
  assert.equal(validateInlineNumber('-1', 'loss').ok, false)

  assert.deepEqual(validateInlineNumber('.5', 'price'), { ok: true, value: 0.5 })
  assert.equal(validateInlineNumber('1.12345', 'price').ok, false)
})

test('planFillDown：用量跳过分码行，单价跳过有配料单独单价的行，损耗不跳过', () => {
  const r1 = makeRow({ id: '1', usageMode: 'UNIFORM', usageQty: 1.2 })
  const r2 = makeRow({ id: '2', usageMode: 'BY_SIZE' })
  const r3 = makeRow({ id: '3', usageMode: 'UNIFORM', skus: [makeSku({ refPrice: 2.5 })] })
  const r4 = makeRow({ id: '4', usageMode: 'BY_SIZE' })
  const rows = [r1, r2, r3, r4]

  const usagePlan = planFillDown(rows, r1, 'usage')
  assert.equal(usagePlan.noRowsBelow, false)
  assert.deepEqual(usagePlan.targets.map((r) => r.id), ['3'])
  assert.deepEqual(usagePlan.skipped.map((s) => [s.row.id, s.reason]), [
    ['2', 'by_size'],
    ['4', 'by_size'],
  ])
  assert.deepEqual(formatFillDownMessage('usage', '1.2', usagePlan), {
    ok: true,
    text: '往下 1 行的用量都填成 1.2，2 行是分码的没填',
  })

  const pricePlan = planFillDown(rows, r1, 'price')
  assert.deepEqual(pricePlan.targets.map((r) => r.id), ['2', '4'])
  assert.deepEqual(pricePlan.skipped.map((s) => [s.row.id, s.reason]), [['3', 'sku_price']])

  const lossPlan = planFillDown(rows, r1, 'loss')
  assert.deepEqual(lossPlan.targets.map((r) => r.id), ['2', '3', '4'])
  assert.equal(lossPlan.skipped.length, 0)

  const lastPlan = planFillDown(rows, r4, 'usage')
  assert.equal(lastPlan.noRowsBelow, true)
  assert.deepEqual(formatFillDownMessage('usage', '1.2', lastPlan), { ok: false, text: '下面没有行了' })
})

// ---------- 5. copyRowsFromPack / 版本默认 / 最近款 ----------

test('copyRowsFromPack：颜色、尺码对不上的丢掉/空着，分码用量过滤，未对上款色计数准确', () => {
  const target = {
    colors: [
      { id: 'c-khaki', code: 'KQ', name: '卡其', hex: '#b59a6d' },
      { id: 'c-green', code: 'GN', name: '军绿', hex: '#4a5d4a' },
    ],
    sizes: ['29', '30', '31'],
  }

  const srcRows = [
    // 1. 随款色：有卡其和藏青黑（藏青黑目标没有→丢掉），缺军绿 → 计入 unmatchedColorRows
    makeRow({
      id: 'src-1',
      skuMode: 'BY_COLOR',
      skus: [
        makeSku({ colorId: 'c-khaki', colorName: '旧名卡其', materialSkuId: 's-kq' }),
        makeSku({ colorId: 'c-navy', colorName: '藏青黑', materialSkuId: 's-bk' }),
      ],
    }),
    // 2. 随款色和尺码 + 分码用量：两色都有但尺码缺 31、多 28 → 颜色对得上(不计入 unmatchedColorRows)，尺码丢 28、缺 31
    makeRow({
      id: 'src-2',
      skuMode: 'BY_COLOR_SIZE',
      usageMode: 'BY_SIZE',
      usageQty: null,
      sizeUsages: { '28': 1.1, '29': 1.2, '30': 1.3 },
      skus: [
        makeSku({ colorId: 'c-khaki', sizeCode: '28', materialSkuId: 's-k28' }),
        makeSku({ colorId: 'c-khaki', sizeCode: '29', materialSkuId: 's-k29' }),
        makeSku({ colorId: 'c-khaki', sizeCode: '30', materialSkuId: 's-k30' }),
        makeSku({ colorId: 'c-green', sizeCode: '29', materialSkuId: 's-g29' }),
        makeSku({ colorId: 'c-green', sizeCode: '30', materialSkuId: 's-g30' }),
      ],
    }),
    // 3. 随款色和尺码：缺军绿 → 计入 unmatchedColorRows
    makeRow({
      id: 'src-3',
      skuMode: 'BY_COLOR_SIZE',
      skus: [
        makeSku({ colorId: 'c-khaki', sizeCode: '29', materialSkuId: 's-k29' }),
        makeSku({ colorId: 'c-khaki', sizeCode: '30', materialSkuId: 's-k30' }),
        makeSku({ colorId: 'c-khaki', sizeCode: '31', materialSkuId: 's-k31' }),
      ],
    }),
    // 4. 固定：原样保留，不计入
    makeRow({
      id: 'src-4',
      skuMode: 'FIXED',
      skus: [makeSku({ materialSkuId: 's-fix' })],
    }),
  ]

  let seq = 0
  const result = copyRowsFromPack(srcRows, target, () => String(--seq))
  assert.equal(result.rows.length, 4)
  assert.deepEqual(result.rows.map((r) => r.id), ['-1', '-2', '-3', '-4'])
  assert.equal(result.unmatchedColorRows, 2)
  assert.equal(result.unmatchedSizeRows, 1)

  // 行 1 只留卡其，且颜色名刷新成目标款的
  assert.deepEqual(
    result.rows[0].skus.map((s) => [s.colorId, s.colorName, s.materialSkuId]),
    [['c-khaki', '卡其', 's-kq']],
  )
  // 行 2 丢掉 28，留 29、30；分码用量只留 29、30
  assert.deepEqual(result.rows[1].sizeUsages, { '29': 1.2, '30': 1.3 })
  assert.deepEqual(
    result.rows[1].skus.map((s) => `${s.colorId}:${s.sizeCode}`),
    ['c-khaki:29', 'c-khaki:30', 'c-green:29', 'c-green:30'],
  )
  // 行 4 固定原样保留
  assert.equal(result.rows[3].skus[0]?.materialSkuId, 's-fix')
})

test('pickDefaultCopyPackId 与 pushRecentStyle', () => {
  assert.equal(
    pickDefaultCopyPackId([
      { id: 'v3', version: 3, status: 'DRAFT' },
      { id: 'v2', version: 2, status: 'EFFECTIVE' },
      { id: 'v1', version: 1, status: 'VOIDED' },
    ]),
    'v2',
  )
  assert.equal(
    pickDefaultCopyPackId([
      { id: 'v2', version: 2, status: 'DRAFT' },
      { id: 'v1', version: 1, status: 'VOIDED' },
    ]),
    'v2',
  )
  assert.equal(pickDefaultCopyPackId([]), null)

  const recent = pushRecentStyle(
    [
      { id: '1', code: 'S1', name: '款1' },
      { id: '2', code: 'S2', name: '款2' },
      { id: '3', code: 'S3', name: '款3' },
      { id: '4', code: 'S4', name: '款4' },
      { id: '5', code: 'S5', name: '款5' },
    ],
    { id: '3', code: 'S3', name: '款3' },
  )
  assert.deepEqual(recent.map((x) => x.id), ['3', '1', '2', '4', '5'])
  const overflow = pushRecentStyle(recent, { id: '6', code: 'S6', name: '款6' })
  assert.deepEqual(overflow.map((x) => x.id), ['6', '3', '1', '2', '4'])
})

// ---------- 6. 拆分与换规格 ----------

test('splitSkusBySize / splitColorSkusBySize：带上原 SKU 和 refPrice', () => {
  const fixedRow = makeRow({
    skuMode: 'FIXED',
    skus: [makeSku({ materialSkuId: 'bag-s', skuSpec: '40*45cm', refPrice: 0.58 })],
  })
  const bySize = splitSkusBySize(fixedRow, ['28', '29', '30'])
  assert.deepEqual(
    bySize.map((s) => [s.colorId, s.sizeCode, s.materialSkuId, s.refPrice]),
    [
      [null, '28', 'bag-s', 0.58],
      [null, '29', 'bag-s', 0.58],
      [null, '30', 'bag-s', 0.58],
    ],
  )

  const colorRow = makeRow({
    skuMode: 'BY_COLOR',
    skus: [
      makeSku({ colorId: 'c1', colorName: '卡其', materialSkuId: 'z-kq-16', skuSpec: '16.5cm', refPrice: 1.2 }),
      makeSku({ colorId: 'c2', colorName: '黑色', materialSkuId: 'z-bk-16', skuSpec: '16.5cm', refPrice: 1.25 }),
    ],
  })
  const byColorSize = splitColorSkusBySize(colorRow, ['28', '29'])
  assert.deepEqual(
    byColorSize.map((s) => [s.colorId, s.sizeCode, s.materialSkuId, s.refPrice]),
    [
      ['c1', '28', 'z-kq-16', 1.2],
      ['c1', '29', 'z-kq-16', 1.2],
      ['c2', '28', 'z-bk-16', 1.25],
      ['c2', '29', 'z-bk-16', 1.25],
    ],
  )
})

test('applySpecSwapToRow：固定首次换规格转 BY_SIZE，随款色首次换规格转 BY_COLOR_SIZE', () => {
  const bagSkus = [
    { id: 'bag-45', code: 'P01-45', colorId: null, colorCode: null, colorName: null, colorHex: null, spec: '40*45cm', status: 1 },
    { id: 'bag-55', code: 'P01-55', colorId: null, colorCode: null, colorName: null, colorHex: null, spec: '40*55cm', status: 1 },
  ]
  const fixedRow = makeRow({
    skuMode: 'FIXED',
    skus: [makeSku({ materialSkuId: 'bag-45', skuCode: 'P01-45', skuColorName: null, skuSpec: '40*45cm', refPrice: 0.58 })],
  })
  const swappedFixed = applySpecSwapToRow({
    row: fixedRow,
    sizes: ['28', '29', '30', '31'],
    colors: [],
    materialSkus: bagSkus,
    targetSizes: ['30', '31'],
    targetSpec: '40*55cm',
  })
  assert.equal(swappedFixed.skuMode, 'BY_SIZE')
  assert.equal(swappedFixed.ok, true)
  assert.equal(swappedFixed.updatedCount, 2)
  assert.deepEqual(
    swappedFixed.skus.map((s) => [s.sizeCode, s.materialSkuId, s.skuSpec]),
    [
      ['28', 'bag-45', '40*45cm'],
      ['29', 'bag-45', '40*45cm'],
      ['30', 'bag-55', '40*55cm'],
      ['31', 'bag-55', '40*55cm'],
    ],
  )

  const colors = [
    { id: 'c1', code: 'KQ', name: '卡其', hex: '#b59a6d' },
    { id: 'c2', code: 'BK', name: '黑色', hex: '#1f1f1f' },
  ]
  const zipSkus = [
    { id: 'z-kq-16', code: 'Z-KQ-16', colorId: 'c1', colorCode: 'KQ', colorName: '卡其', colorHex: '#b59a6d', spec: '16.5cm', status: 1 },
    { id: 'z-kq-17', code: 'Z-KQ-17', colorId: 'c1', colorCode: 'KQ', colorName: '卡其', colorHex: '#b59a6d', spec: '17.5cm', status: 1 },
    { id: 'z-bk-16', code: 'Z-BK-16', colorId: 'c2', colorCode: 'BK', colorName: '黑色', colorHex: '#1f1f1f', spec: '16.5cm', status: 1 },
    // 黑色故意缺 17.5cm
  ]
  const colorRow = makeRow({
    skuMode: 'BY_COLOR',
    skus: [
      makeSku({ colorId: 'c1', colorName: '卡其', materialSkuId: 'z-kq-16', skuSpec: '16.5cm' }),
      makeSku({ colorId: 'c2', colorName: '黑色', materialSkuId: 'z-bk-16', skuSpec: '16.5cm' }),
    ],
  })
  const swappedColor = applySpecSwapToRow({
    row: colorRow,
    sizes: ['28', '29'],
    colors,
    materialSkus: zipSkus,
    targetSizes: ['29'],
    targetSpec: '17.5cm',
  })
  assert.equal(swappedColor.skuMode, 'BY_COLOR_SIZE')
  assert.equal(swappedColor.ok, false)
  assert.equal(swappedColor.updatedCount, 1)
  assert.match(swappedColor.message, /1 格换成 17\.5cm；黑色 · 29 没有这个规格，没改/)
  assert.deepEqual(
    swappedColor.skus.map((s) => [s.colorId, s.sizeCode, s.materialSkuId]),
    [
      ['c1', '28', 'z-kq-16'],
      ['c1', '29', 'z-kq-17'],
      ['c2', '28', 'z-bk-16'],
      ['c2', '29', 'z-bk-16'],
    ],
  )
})

test('页面上的行是 Vue 响应式代理：拆分、换规格、复制都不能抛 DataCloneError（12-05 换规格时整个页签白掉）', () => {
  const bagSkus = [
    { id: 'bag-45', code: 'P01-45', colorId: null, colorCode: null, colorName: null, colorHex: null, spec: '40*45cm', status: 1 },
    { id: 'bag-55', code: 'P01-55', colorId: null, colorCode: null, colorName: null, colorHex: null, spec: '40*55cm', status: 1 },
  ]
  const row = reactive(makeRow({
    skuMode: 'BY_SIZE',
    skus: ['28', '29'].map((sz) => makeSku({ sizeCode: sz, materialSkuId: 'bag-45', skuSpec: '40*45cm', image: { id: '1', url: '/a', thumbUrl: null, name: 'a', size: 1 } })),
  }))
  const swapped = applySpecSwapToRow({ row, sizes: ['28', '29'], colors: [], materialSkus: bagSkus, targetSizes: ['29'], targetSpec: '40*55cm' })
  assert.deepEqual(swapped.skus.map((s) => s.materialSkuId), ['bag-45', 'bag-55'])
  const fixed = reactive(makeRow({ skuMode: 'FIXED', skus: [makeSku({ materialSkuId: 'bag-45' })] }))
  assert.equal(splitSkusBySize(fixed, ['28', '29']).length, 2)
  const colored = reactive(makeRow({ skuMode: 'BY_COLOR', skus: [makeSku({ colorId: 'c1', materialSkuId: 'z1' })] }))
  assert.equal(splitColorSkusBySize(colored, ['28', '29']).length, 2)
  const copied = copyRowsFromPack(reactive([makeRow({ skuMode: 'FIXED', skus: [makeSku({ materialSkuId: 'bag-45' })] })]), { colors: [], sizes: ['28'] }, () => '-1')
  assert.equal(copied.rows.length, 1)
})

test('specSegments：一段的码断开时只写"N 个码"，全文留给鼠标提示（号型码断成几截放不下）', () => {
  const sizes = ['155/63A', '155/65A', '155/67A', '160/66A', '160/68A', '160/70A', '165/70A']
  const spec = (i) => (i === 3 ? '20cm' : '16cm')
  const row = makeRow({ skuMode: 'BY_SIZE', skus: sizes.map((sz, i) => makeSku({ sizeCode: sz, skuSpec: spec(i) })) })
  const disp = specSegments(row, sizes)
  const seg16 = disp.segments.find((s) => s.label === '16cm')
  assert.equal(seg16.runsText, '6 个码')
  assert.equal(seg16.runsFull, '155/63A–155/67A、160/68A–165/70A')
  assert.equal(disp.segments.find((s) => s.label === '20cm').runsText, '160/66A')
  // 短码放得下就全写
  const pants = makeRow({ skuMode: 'BY_SIZE', skus: SIZES.map((sz, i) => makeSku({ sizeCode: sz, skuSpec: i % 2 ? '18cm' : '16cm' })) })
  assert.equal(specSegments(pants, SIZES).segments[0].runsText, '28、30、32、34')
})
