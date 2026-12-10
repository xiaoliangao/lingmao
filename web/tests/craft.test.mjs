import assert from 'node:assert/strict'
import test from 'node:test'
import { fmtTol, parseSizeValue, parseTol } from '../src/views/style/style/craftTol.ts'
import {
  analyzeSizeChart,
  applyImportToDraft,
  hydrateCraftDraft,
  joinSplit,
  prepareCraftForm,
  pruneSplits,
  runsFor,
  splitRun,
  visibleReadonlySizes,
} from '../src/views/style/style/craftRuns.ts'

// ---------- 1. 公差解析与显示（craftTol.ts） ----------

test('parseTol：1、±1、+1/-0.5、-0.5/+1、+1 -0.5、+1 和各种合法写法', () => {
  assert.deepEqual(parseTol('1'), { tolPlus: 1, tolMinus: 1, bad: null })
  assert.deepEqual(parseTol(1), { tolPlus: 1, tolMinus: 1, bad: null })
  assert.deepEqual(parseTol('±1'), { tolPlus: 1, tolMinus: 1, bad: null })
  assert.deepEqual(parseTol('± 0.5cm'), { tolPlus: 0.5, tolMinus: 0.5, bad: null })
  assert.deepEqual(parseTol('+/-1.5'), { tolPlus: 1.5, tolMinus: 1.5, bad: null })
  assert.deepEqual(parseTol('+1/-0.5'), { tolPlus: 1, tolMinus: 0.5, bad: null })
  assert.deepEqual(parseTol('-0.5/+1'), { tolPlus: 1, tolMinus: 0.5, bad: null })
  assert.deepEqual(parseTol('+1 -0.5'), { tolPlus: 1, tolMinus: 0.5, bad: null })
  assert.deepEqual(parseTol('+1 / −0.5'), { tolPlus: 1, tolMinus: 0.5, bad: null })
  assert.deepEqual(parseTol('+1, -0.5'), { tolPlus: 1, tolMinus: 0.5, bad: null })
  assert.deepEqual(parseTol('+1'), { tolPlus: 1, tolMinus: 0, bad: null })
  assert.deepEqual(parseTol('-0.5'), { tolPlus: 0, tolMinus: 0.5, bad: null })
  assert.deepEqual(parseTol(''), { tolPlus: null, tolMinus: null, bad: null })
  assert.deepEqual(parseTol(null), { tolPlus: null, tolMinus: null, bad: null })
})

test('parseTol：读不出来的、同号两项、超范围或超两位小数标 bad', () => {
  assert.deepEqual(parseTol('大概1cm'), { tolPlus: null, tolMinus: null, bad: '大概1cm' })
  assert.deepEqual(parseTol('+1/+2'), { tolPlus: null, tolMinus: null, bad: '+1/+2' })
  assert.deepEqual(parseTol('-1/-2'), { tolPlus: null, tolMinus: null, bad: '-1/-2' })
  assert.deepEqual(parseTol('100'), { tolPlus: null, tolMinus: null, bad: '100' })
  assert.deepEqual(parseTol('1.234'), { tolPlus: null, tolMinus: null, bad: '1.234' })
})

test('fmtTol 与 parseTol 往返一致', () => {
  assert.equal(fmtTol(1, 1), '±1')
  assert.equal(fmtTol(1, 0.5), '+1 / −0.5')
  assert.equal(fmtTol(1, 0), '+1 / −0')
  assert.equal(fmtTol(null, null), '')
  assert.equal(fmtTol(null, null, '看不懂'), '看不懂')

  assert.deepEqual(parseTol(fmtTol(1, 1)), { tolPlus: 1, tolMinus: 1, bad: null })
  assert.deepEqual(parseTol(fmtTol(1, 0.5)), { tolPlus: 1, tolMinus: 0.5, bad: null })
  assert.deepEqual(parseTol(fmtTol(1, 0)), { tolPlus: 1, tolMinus: 0, bad: null })
})

test('parseSizeValue：正数（<=2位小数）、/ 和 -、空、读不出来的', () => {
  assert.deepEqual(parseSizeValue(''), { empty: true, value: null, bad: null })
  assert.deepEqual(parseSizeValue('  '), { empty: true, value: null, bad: null })
  assert.deepEqual(parseSizeValue('/'), { empty: false, value: '/', bad: null })
  assert.deepEqual(parseSizeValue('／'), { empty: false, value: '/', bad: null })
  assert.deepEqual(parseSizeValue('-'), { empty: false, value: '/', bad: null })
  assert.deepEqual(parseSizeValue('52.5'), { empty: false, value: 52.5, bad: null })
  assert.deepEqual(parseSizeValue('52.25cm'), { empty: false, value: 52.25, bad: null })
  assert.deepEqual(parseSizeValue('0'), { empty: false, value: null, bad: '0' })
  assert.deepEqual(parseSizeValue('-5'), { empty: false, value: null, bad: '-5' })
  assert.deepEqual(parseSizeValue('1000'), { empty: false, value: null, bad: '1000' })
  assert.deepEqual(parseSizeValue('52.123'), { empty: false, value: null, bad: '52.123' })
  assert.deepEqual(parseSizeValue('约50'), { empty: false, value: null, bad: '约50' })
})

// ---------- 2. 合并段（runsFor） ----------

test('runsFor：挨着一样的数合并、"/" 也合、空值不合、splits 断开且可合并', () => {
  const sizes = ['S', 'M', 'L', 'XL', '2XL']
  const row = {
    values: { S: 50, M: 50, L: '/', XL: '/', '2XL': 54 },
    splits: [],
  }
  assert.deepEqual(runsFor(row, sizes, true), [
    { from: 0, to: 1, sizes: ['S', 'M'], value: 50, canJoin: false },
    { from: 2, to: 3, sizes: ['L', 'XL'], value: '/', canJoin: false },
    { from: 4, to: 4, sizes: ['2XL'], value: 54, canJoin: false },
  ])

  // 空值不合并
  const rowWithEmpty = { values: { S: 50, XL: 50 }, splits: [] }
  assert.deepEqual(runsFor(rowWithEmpty, sizes, true), [
    { from: 0, to: 0, sizes: ['S'], value: 50, canJoin: false },
    { from: 1, to: 1, sizes: ['M'], value: null, canJoin: false },
    { from: 2, to: 2, sizes: ['L'], value: null, canJoin: false },
    { from: 3, to: 3, sizes: ['XL'], value: 50, canJoin: false },
    { from: 4, to: 4, sizes: ['2XL'], value: null, canJoin: false },
  ])

  // splits 断开处不合，并标记 canJoin = true
  const rowSplit = { values: { S: 50, M: 50, L: 50 }, splits: ['M'] }
  assert.deepEqual(runsFor(rowSplit, ['S', 'M', 'L'], true), [
    { from: 0, to: 0, sizes: ['S'], value: 50, canJoin: false },
    { from: 1, to: 2, sizes: ['M', 'L'], value: 50, canJoin: true },
  ])
})

test('runsFor：勾掉合并时一格一个、不跨部位、不跨尺码组外边界', () => {
  const sizes = ['S', 'M', 'L']
  const rowA = { values: { S: 50, M: 50, L: 50 }, splits: ['M'] }
  const rowB = { values: { S: 50, M: 50, L: 50 }, splits: [] }

  // mergeOn = false：一格一个，canJoin 都是 false
  assert.deepEqual(runsFor(rowA, sizes, false), [
    { from: 0, to: 0, sizes: ['S'], value: 50, canJoin: false },
    { from: 1, to: 1, sizes: ['M'], value: 50, canJoin: false },
    { from: 2, to: 2, sizes: ['L'], value: 50, canJoin: false },
  ])

  // 不跨部位：每行各自独立计算合并段
  const runsA = runsFor(rowA, sizes, true)
  const runsB = runsFor(rowB, sizes, true)
  assert.equal(runsA.length, 2)
  assert.equal(runsB.length, 1)

  // 不跨组内 / 组外边界
  const extra = new Set(['XL'])
  const rowExtra = { values: { S: 50, M: 50, L: 50, XL: 50 }, splits: [] }
  assert.deepEqual(runsFor(rowExtra, ['S', 'M', 'L', 'XL'], true, extra), [
    { from: 0, to: 2, sizes: ['S', 'M', 'L'], value: 50, canJoin: false },
    { from: 3, to: 3, sizes: ['XL'], value: 50, canJoin: false },
  ])
})

// ---------- 3. 拆开 / 合并改 splits、离开格重新合 ----------

test('splitRun / joinSplit / pruneSplits 正确维护 splits', () => {
  const sizes = ['165/76', '165/80', '165/84', '170/80']
  // 拆开 0..2：把 165/80、165/84 加进 splits
  const afterSplit = splitRun([], sizes, 0, 2)
  assert.deepEqual(afterSplit, ['165/80', '165/84'])
  // 重复拆开不产生重复项
  assert.deepEqual(splitRun(afterSplit, sizes, 0, 2), ['165/80', '165/84'])

  // 合并 165/80：从 splits 移除，保留 165/84
  const afterJoin = joinSplit(afterSplit, '165/80')
  assert.deepEqual(afterJoin, ['165/84'])

  // 改了值以后离开格清理失效 split：165/80 改成了 99（和 165/76 不一样），只保留还相等的 split
  const edited = {
    values: { '165/76': 98, '165/80': 99, '165/84': 99, '170/80': 102 },
    splits: ['165/80', '165/84'],
  }
  assert.deepEqual(pruneSplits(edited, sizes), ['165/84'])
})

// ---------- 4. "N 格没填" 统计（analyzeSizeChart） ----------

test('analyzeSizeChart：整列空着不算漏填，只算填了一部分的码，"/" 算已填', () => {
  const sizes = ['S', 'M', 'L', 'XL']
  const rows = [
    { part: '衣长', tolPlus: 1, tolMinus: 1, method: null, values: { S: 68, L: 72 }, splits: [] },
    { part: '胸围', tolPlus: 1, tolMinus: 1, method: null, values: { S: 100, L: '/' }, splits: [] },
    { part: '袖长', tolPlus: 1, tolMinus: 1, method: null, values: { L: 60 }, splits: [] },
    // 没填部位名的空行不计入
    { part: '  ', tolPlus: null, tolMinus: null, method: null, values: {}, splits: [] },
  ]
  const stat = analyzeSizeChart(rows, sizes)
  assert.equal(stat.namedCount, 3)
  assert.deepEqual(stat.exportSizes, ['S', 'L'])
  assert.deepEqual([...stat.emptySizes], ['M', 'XL'])
  assert.deepEqual([...stat.partialSizes], ['S'])
  // 只有 S 填了 2/3，缺 1 格（2:S）；M、XL 整列空着不计入；L 填满（含 '/'）不计入
  assert.equal(stat.missingCount, 1)
  assert.equal(stat.missingCells.has('2:S'), true)
  assert.equal(stat.missingCells.has('0:M'), false)
})

// ---------- 5. 只读去掉整列空的码（visibleReadonlySizes） ----------

test('visibleReadonlySizes：只读去掉整列空的码，保留有数或 "/" 的码', () => {
  const sizes = ['XS', 'S', 'M', 'L', 'XL', '2XL']
  const rows = [
    { part: '衣长', values: { S: 68, L: 72 } },
    { part: '开叉', values: { M: '/', L: 15 } },
  ]
  assert.deepEqual(visibleReadonlySizes(rows, sizes), ['S', 'M', 'L'])
  assert.deepEqual(visibleReadonlySizes([], sizes), [])
})

// ---------- 6. 导入应用与保存前校验 ----------

test('applyImportToDraft：记录导入前差异、没认出尺寸表时保留原表、只覆盖认出的段落', () => {
  let seq = 0
  const keyGen = () => `k-${++seq}`
  const base = hydrateCraftDraft(
    {
      sizeChart: [
        { part: '衣长', tolPlus: 1, tolMinus: 1, method: '肩高点量', values: { S: 68, M: 70 }, splits: [] },
      ],
      texts: [
        { section: 'CUT', content: '标准裁剪', standard: true },
        { section: 'DETAIL', content: '原来写的细则', standard: false },
      ],
      packingMode: 'FLAT',
      standardTime: '2026-12-08 10:00:00',
    },
    keyGen,
  )

  const imported = applyImportToDraft(
    base,
    {
      fileName: 'test.xlsx',
      notes: [],
      tables: [{ index: 0, where: 'Sheet1 第 4 行', code: null }],
      table: 0,
      direction: 'H',
      code: null,
      name: null,
      sizeGroup: {
        status: 'OTHER_GROUP',
        sizes: ['S', 'M', 'XL'],
        extra: ['XL'],
        groupId: '2',
        groupName: '大码组',
        canSwitch: true,
        canCreate: false,
        baseSize: 'M',
      },
      sizeChart: [
        {
          part: '衣长',
          tolPlus: 1,
          tolMinus: 1,
          method: '肩高点量',
          values: { S: 68, M: 71, XL: 75 },
          splits: [],
          merged: [],
          filled: ['XL'],
          bad: {},
          tolText: '±1',
          tolBad: false,
        },
      ],
      texts: [{ section: 'CUT', content: '新裁剪要求', standard: false }],
      packingMode: null,
    },
    keyGen,
  )

  assert.deepEqual(imported.extraSizes, ['XL'])
  assert.equal(imported.sizeChart.length, 1)
  // M 原来是 70，导入变成 71 → 记进 diffPrev；S 仍是 68 不记
  assert.deepEqual(imported.sizeChart[0].diffPrev, { M: 70 })
  assert.deepEqual(imported.sizeChart[0].filled, ['XL'])
  // 认出来的 CUT 更新，没认出来的 DETAIL 保持不变，packingMode 为 null 时不覆盖
  assert.equal(imported.texts.find((t) => t.section === 'CUT')?.content, '新裁剪要求')
  assert.equal(imported.texts.find((t) => t.section === 'CUT')?.standard, false)
  assert.equal(imported.texts.find((t) => t.section === 'DETAIL')?.content, '原来写的细则')
  assert.equal(imported.packingMode, 'FLAT')
})

test('prepareCraftForm：拦截读不出来的格子/公差、去掉不在尺码组里的码和临时标记', () => {
  let seq = 0
  const draft = hydrateCraftDraft(null, () => `k-${++seq}`)
  draft.sizeChart = [
    {
      _key: 'r1',
      part: '衣长',
      tolPlus: 1,
      tolMinus: 0.5,
      method: '  肩高点量  ',
      values: { S: 68, M: 68, L: 72, XL: 74 },
      splits: ['M', 'L', 'XL'],
      filled: ['M'],
      diffPrev: { S: 67 },
    },
    // 纯空行会被忽略
    { _key: 'r2', part: ' ', tolPlus: null, tolMinus: null, method: null, values: {}, splits: [] },
  ]
  draft.extraSizes = ['XL']
  draft.texts.find((t) => t.section === 'DETAIL').content = '前片暗门襟'
  draft.packingMode = 'FLAT'

  const okRes = prepareCraftForm(draft, ['S', 'M', 'L'])
  assert.equal(okRes.ok, true)
  if (okRes.ok) {
    assert.deepEqual(okRes.form, {
      sizeChart: [
        {
          part: '衣长',
          tolPlus: 1,
          tolMinus: 0.5,
          method: '肩高点量',
          values: { S: 68, M: 68, L: 72 },
          // L 和 M 值不同，失效的 split 被清掉；XL 不在尺码组里被去掉；M 保留
          splits: ['M'],
        },
      ],
      texts: [{ section: 'DETAIL', content: '前片暗门襟' }],
      packingMode: 'FLAT',
    })
  }

  // 有读不出来的格子或公差时拦截并指出具体格子
  draft.sizeChart[0].bad = { L: '大约70' }
  draft.sizeChart[0].tolBadText = '随便'
  const badRes = prepareCraftForm(draft, ['S', 'M', 'L'])
  assert.equal(badRes.ok, false)
  if (!badRes.ok) {
    assert.match(badRes.errors[0], /衣长 公差「随便」/)
    assert.match(badRes.errors[0], /衣长 L「大约70」/)
  }
})
