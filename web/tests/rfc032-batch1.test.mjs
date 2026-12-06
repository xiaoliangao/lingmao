import assert from 'node:assert/strict'
import test from 'node:test'
import { reactive } from 'vue'
import { buildImportedBomRows } from '../src/views/style/style/bomTable.ts'
import { filterMaterialColorOptions } from '../src/views/style/style/bomColorway.ts'
import { newClientAction } from '../src/utils/clientAction.ts'
import { buildFillQtys, hasPositiveQty, shippableQty } from '../src/views/fg/doc/fgMatrix.ts'
import {
  buildBatchFollowPayload,
  planIssuableQtys,
  planStockFillQtys,
  remainingLotQty,
  sourceActionBucketKey,
} from '../src/components/doc/invFill.ts'
import {
  computeScheduleRemainQtys,
  formatExcelFillSummary,
  hasMixedPrices,
  syncUniformPrice,
} from '../src/utils/orderSku.ts'
import { buildCutQtysByOrderQty, hasCutQty } from '../src/views/production/order/cutMatrix.ts'
import {
  adjacentCountSkuId,
  fillVisibleUnfilledWithBook,
  filterCountItems,
} from '../src/views/inventory/count/countHelpers.ts'
import { buildBatchPassQcForm, canBatchPassQcRow } from '../src/views/quality/inspection/qcBatch.ts'

// ---------- Bug A：BOM 导入响应式代理不抛 DataCloneError ----------

test('Bug A：buildImportedBomRows 处理 reactive() 包裹的导入行不抛 DataCloneError 且深拷贝独立', () => {
  const sourceItems = reactive([
    {
      id: 'orig-1',
      seq: 3,
      part: 'MAIN',
      materialId: 'm1',
      materialCode: 'F01',
      materialName: '斜纹棉',
      materialType: 'FABRIC',
      materialStatus: 1,
      skuMode: 'BY_COLOR',
      usageMode: 'BY_SIZE',
      usageQty: null,
      sizeUsages: { M: 1.2, L: 1.3 },
      unit: 'M',
      lossPct: 3,
      source: 'PURCHASE',
      supplierId: 'sup1',
      supplierName: '面料厂',
      refPrice: 22.5,
      priceSourceId: null,
      priceTaxIncluded: true,
      priceFreightIncluded: true,
      remark: '导入行',
      skus: [
        {
          colorId: 'c1',
          colorCode: 'BK',
          colorName: '黑色',
          colorHex: '#000000',
          sizeCode: null,
          materialSkuId: 'sku-1',
          skuCode: 'F01-BK',
          skuColorId: 'c1',
          skuColorName: '黑色',
          skuColorHex: '#000000',
          skuSpec: '150cm',
          skuStatus: 1,
          refPrice: 22.5,
          image: { id: 'img1', url: '/f1', thumbUrl: '/t1', name: 'a.jpg', size: 100 },
        },
      ],
      unitCost: 27,
      image: { id: 'img0', url: '/f0', thumbUrl: '/t0', name: 'm.jpg', size: 80 },
    },
  ])

  let seq = 0
  const built = buildImportedBomRows(sourceItems, () => String(--seq))
  assert.equal(built.length, 1)
  assert.equal(built[0].id, '-1')
  assert.equal(built[0].seq, 0)
  assert.equal(built[0].unitCost, null)
  assert.equal(built[0].image, null)
  assert.equal(built[0].skus[0].skuCode, 'F01-BK')

  // 修改源对象不影响已导入副本
  sourceItems[0].sizeUsages.M = 9.9
  sourceItems[0].skus[0].skuSpec = '180cm'
  assert.equal(built[0].sizeUsages.M, 1.2)
  assert.equal(built[0].skus[0].skuSpec, '150cm')
})

// ---------- Bug B：登记回货分批传图（数组元素含 Vue Proxy）不抛 DataCloneError ----------

test('Bug B：newClientAction 与照片映射处理 reactive() 续传后的照片代理数组不抛 DataCloneError', () => {
  const form = reactive({
    receiptDate: '2026-12-06',
    warehouseId: 'wh-1',
    photos: [{ url: '/p1.jpg', thumbUrl: '/p1-s.jpg', name: '1.jpg', size: 1024 }],
  })
  // 模拟 ImageUpload 续传：[...reactiveArray, plainUploadedObject] -> 第一张图仍是 Proxy
  const appended = [...form.photos, { url: '/p2.jpg', thumbUrl: '/p2-s.jpg', name: '2.jpg', size: 2048 }]
  form.photos = appended

  const req = newClientAction(
    {
      receiptDate: form.receiptDate,
      warehouseId: form.warehouseId,
      photos: form.photos.map(({ url, thumbUrl, name, size }) => ({ url, thumbUrl, name, size })),
      items: [{ prdOrderItemId: 'i1', qty: 10, defectQty: 0, remark: null }],
    },
    '11111111-1111-4111-8111-111111111111',
  )
  assert.equal(req.clientActionId, '11111111-1111-4111-8111-111111111111')
  assert.equal(req.photos.length, 2)

  // 直接传入含 Proxy 元素的 reactive 对象也不报错
  const direct = newClientAction(form, '22222222-2222-4222-8222-222222222222')
  assert.equal(direct.photos.length, 2)
  form.photos[0].name = 'mutated.jpg'
  assert.equal(req.photos[0].name, '1.jpg')
  assert.equal(direct.photos[0].name, '1.jpg')
})

// ---------- #1：成品出入库单填数 ----------

test('#1 shippableQty：按 100% 未发与库存取小，不按 103% 超发', () => {
  assert.equal(shippableQty({ orderQty: 100, shippedQty: 0, maxQty: 103, stockQty: 200 }), 100)
  assert.equal(shippableQty({ orderQty: 100, shippedQty: 30, maxQty: 73, stockQty: 200 }), 70)
  assert.equal(shippableQty({ orderQty: 100, shippedQty: 30, maxQty: 73, stockQty: 45 }), 45)
  assert.equal(shippableQty({ orderQty: 100, shippedQty: 101, maxQty: 2, stockQty: 50 }), 0)
  assert.equal(shippableQty({ orderQty: 100, shippedQty: 0, maxQty: 103, stockQty: 0 }), 0)
})

test('#1 buildFillQtys / hasPositiveQty：过滤 0 与负数并准确判空', () => {
  const filled = buildFillQtys(['a', 'b', 'c'], (id) => ({ a: 12, b: 0, c: -5 }[id] ?? 0))
  assert.deepEqual(filled, { a: 12 })
  assert.equal(hasPositiveQty([{}, { x: 0 }]), false)
  assert.equal(hasPositiveQty([{}, { a: 1 }]), true)
})

// ---------- #2 & #5：待到料批量跟进、幂等键、领料按可领填、拆缸号剩余数、调拨按库存填 ----------

test('#5 remainingLotQty：拆缸号新行自动填剩余数，不小于 0 且无浮点尾差', () => {
  assert.equal(remainingLotQty(100, 60), 40)
  assert.equal(remainingLotQty(100, 85), 15)
  assert.equal(remainingLotQty(100, 100), 0)
  assert.equal(remainingLotQty(100, 105), 0)
  assert.equal(remainingLotQty(10.5, 3.2), 7.3)
  assert.equal(remainingLotQty(null, 10), 0)
})

test('#5 planIssuableQtys：领料按 min(还差, 库存) 填，库存未知按还差，同 SKU 多行扣减余量', () => {
  const res = planIssuableQtys([
    { materialSkuId: 's1', suggestQty: 100, stockQty: 60 },
    { materialSkuId: 's2', suggestQty: 30, stockQty: 80 },
    { materialSkuId: 's3', suggestQty: 25, stockQty: null },
    { materialSkuId: 's1', suggestQty: 20, stockQty: 60 },
  ])
  assert.deepEqual(res, [60, 30, 25, 0])
})

test('#5 planStockFillQtys：调拨按出仓库存填，0 或未知留 null，同 SKU 不重复占库存', () => {
  const res = planStockFillQtys([
    { materialSkuId: 's1', fromStockQty: 45.5 },
    { materialSkuId: 's2', fromStockQty: 0 },
    { materialSkuId: 's3', fromStockQty: null },
    { materialSkuId: 's1', fromStockQty: 45.5 },
  ])
  assert.deepEqual(res, [45.5, null, null, null])
})

test('Bug 5c sourceActionBucketKey：同采购单不同明细组合分桶不串单，乱序同组命中同一键', () => {
  const k1 = sourceActionBucketKey('PURCHASE', 'po-1', 'PURCHASE_IN', ['i2', 'i1'])
  const k2 = sourceActionBucketKey('PURCHASE', 'po-1', 'PURCHASE_IN', ['i1', 'i2'])
  const k3 = sourceActionBucketKey('PURCHASE', 'po-1', 'PURCHASE_IN', ['i1', 'i3'])
  assert.equal(k1, k2)
  assert.notEqual(k1, k3)
})

test('#2 buildBatchFollowPayload：未填项保留原值，勾选清空传 null', () => {
  const row = { expectDate: '2026-12-20', followNote: '原跟进' }
  assert.deepEqual(
    buildBatchFollowPayload(row, { expectDate: null, clearExpect: false, followNote: '明天发货' }),
    { expectDate: '2026-12-20', followNote: '明天发货' },
  )
  assert.deepEqual(
    buildBatchFollowPayload(row, { expectDate: null, clearExpect: true, followNote: '  ' }),
    { expectDate: null, followNote: '原跟进' },
  )
  assert.deepEqual(
    buildBatchFollowPayload(row, { expectDate: '2026-12-25', clearExpect: false, followNote: '改期并催货' }),
    { expectDate: '2026-12-25', followNote: '改期并催货' },
  )
})

// ---------- #4：BOM 换色弹层搜索 ----------

test('#4 filterMaterialColorOptions：按颜色名与色号大小写不敏感匹配', () => {
  const options = [
    { colorId: '1', colorCode: 'BK01', colorName: '炭黑色', colorHex: '#111', isSameAsStyle: false, skuCount: 1 },
    { colorId: '2', colorCode: 'KH02', colorName: '卡其色', colorHex: '#c3b091', isSameAsStyle: false, skuCount: 1 },
    { colorId: '3', colorCode: null, colorName: '米白', colorHex: '#f5f5dc', isSameAsStyle: false, skuCount: 1 },
  ]
  assert.equal(filterMaterialColorOptions(options, '').length, 3)
  assert.deepEqual(filterMaterialColorOptions(options, 'bk').map((o) => o.colorId), ['1'])
  assert.deepEqual(filterMaterialColorOptions(options, '卡其').map((o) => o.colorId), ['2'])
  assert.deepEqual(filterMaterialColorOptions(options, '不存在'), [])
})

// ---------- #6：需求订单单价直连生效、Excel 摘要、排单填余量 ----------

test('#6 syncUniformPrice：编辑同价单改顶部单价直接生效，多价混合时不误覆盖', () => {
  // 模拟编辑页：已下单 2 个 SKU 都是 100，第 3 个 SKU 未下单不在 values 里
  const uniformValues = {
    s1: { price: 100, lineDueDate: null, remark: null },
    s2: { price: 100, lineDueDate: null, remark: null },
  }
  assert.equal(hasMixedPrices(['s1', 's2', 's3'], uniformValues), false)
  assert.equal(syncUniformPrice(uniformValues, ['s1', 's2', 's3'], 120), true)
  assert.equal(uniformValues.s1.price, 120)
  assert.equal(uniformValues.s2.price, 120)
  assert.equal(uniformValues.s3.price, 120)

  // 混合单价：不自动覆盖
  const mixedValues = {
    s1: { price: 100, lineDueDate: null, remark: null },
    s2: { price: 115, lineDueDate: null, remark: null },
  }
  assert.equal(hasMixedPrices(['s1', 's2', 's3'], mixedValues), true)
  assert.equal(syncUniformPrice(mixedValues, ['s1', 's2', 's3'], 130), false)
  assert.equal(mixedValues.s1.price, 100)
  assert.equal(mixedValues.s2.price, 115)
})

test('#6 formatExcelFillSummary：准确汇报新增与更新款数', () => {
  assert.equal(formatExcelFillSummary(12, 2, 0), '新增 2 款，共填了 12 个 SKU')
  assert.equal(formatExcelFillSummary(8, 0, 1), '更新 1 款，共填了 8 个 SKU')
  assert.equal(formatExcelFillSummary(20, 1, 2), '新增 1 款、更新 2 款，共填了 20 个 SKU')
})

test('#6 computeScheduleRemainQtys：扣除同款其他工厂块已填数，不小于 0', () => {
  const skus = [
    { orderItemId: 'i1', remainQty: 100 },
    { orderItemId: 'i2', remainQty: 50 },
    { orderItemId: 'i3', remainQty: 30 },
  ]
  const res = computeScheduleRemainQtys(skus, [{ i1: 60, i2: 50, i3: 40 }, { i1: 15 }])
  assert.deepEqual(res, { i1: 25, i2: 0, i3: 0 })
})

// ---------- #7：电脑端裁床数按加工数填 ----------

test('#7 buildCutQtysByOrderQty / hasCutQty：按加工件数生成映射', () => {
  const qtys = buildCutQtysByOrderQty([
    { id: '1', qty: 120 },
    { id: '2', qty: 0 },
    { id: '3', qty: 80 },
  ])
  assert.deepEqual(qtys, { '1': 120, '3': 80 })
  assert.equal(hasCutQty(qtys), true)
  assert.equal(hasCutQty({ '1': 0 }), false)
})

// ---------- #8：盘点单规格搜索、未填页保行、回车跳格、仅填可见行 ----------

test('#8 countHelpers：支持规格搜索、未填页保留本轮已改行、按过滤顺序跳格、只填可见未填行', () => {
  const items = [
    { materialSkuId: 'a', skuCode: 'Z-01', materialName: '尼龙拉链', colorName: '黑', spec: '16.5cm', bookQty: 100, countedQty: null },
    { materialSkuId: 'b', skuCode: 'Z-02', materialName: '尼龙拉链', colorName: '黑', spec: '18cm', bookQty: 200, countedQty: null },
    { materialSkuId: 'c', skuCode: 'F-01', materialName: '纯棉布', colorName: '白', spec: '150cm', bookQty: 50, countedQty: 48 },
  ]

  // 规格搜索
  const specFiltered = filterCountItems(items, 'ALL', '18cm')
  assert.deepEqual(specFiltered.map((i) => i.materialSkuId), ['b'])

  // 未填页修改行后仍在列表内，直到 pinned 集合清空
  const pinned = new Set(['a'])
  items[0].countedQty = 95
  const inUnfilled = filterCountItems(items, 'UNFILLED', '', pinned)
  assert.deepEqual(inUnfilled.map((i) => i.materialSkuId), ['a', 'b'])

  // 回车往下、Shift+回车往上按当前过滤列表索引跳转
  assert.equal(adjacentCountSkuId(inUnfilled, 'a', 1), 'b')
  assert.equal(adjacentCountSkuId(inUnfilled, 'b', 1), null)
  assert.equal(adjacentCountSkuId(inUnfilled, 'b', -1), 'a')
  assert.equal(adjacentCountSkuId(inUnfilled, 'a', -1), null)

  // 仅填当前可见的未填行（隐藏的未填行不动）
  items[0].countedQty = null
  const visibleOnly18 = filterCountItems(items, 'UNFILLED', '18cm')
  const filled = fillVisibleUnfilledWithBook(visibleOnly18)
  assert.deepEqual(filled, ['b'])
  assert.equal(items[0].countedQty, null)
  assert.equal(items[1].countedQty, 200)
})

// ---------- #9：质检待检批量合格 ----------

test('#9 qcBatch：复检不能勾，构造的记录与单条验货框一致，无 AQL 抽检数返回 null', () => {
  assert.equal(canBatchPassQcRow({ attemptNo: 1 }), true)
  assert.equal(canBatchPassQcRow({ attemptNo: 2 }), false)

  const form = buildBatchPassQcForm({ kind: 'FINAL', sourceId: 'r-10', aqlSample: 32 }, '2026-12-06')
  assert.deepEqual(form, {
    kind: 'FINAL',
    sourceId: 'r-10',
    inspectDate: '2026-12-06',
    sampleQty: 32,
    defectQty: 0,
    result: 'PASS',
    defectTypes: [],
    note: null,
    photos: [],
    deductAmount: null,
  })
  assert.equal(buildBatchPassQcForm({ kind: 'INCOMING', sourceId: 'd-1', aqlSample: null }, '2026-12-06'), null)
  assert.equal(buildBatchPassQcForm({ kind: 'INCOMING', sourceId: 'd-2', aqlSample: 0 }, '2026-12-06'), null)
})
