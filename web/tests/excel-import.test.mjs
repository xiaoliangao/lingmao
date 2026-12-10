import assert from 'node:assert/strict'
import test from 'node:test'
import {
  buildImportTableForm,
  buildPreviewUrl,
  clearCellIssues,
  computeColumnLayout,
  countSheetProblemRows,
  countTotalIssues,
  emptySheetMessage,
  extractSheetMapping,
  filterSheetRows,
  findFirstIssueLocation,
  getCellIssues,
  getRowIssues,
  headerSignature,
  indexImportIssues,
  isValidIsoDate,
  loadRememberedMapping,
  mappingStorageKey,
  mergeSheetMapping,
  paginateRows,
  removeRowIssues,
  resolveRememberedOptions,
  rowHasIssue,
  saveRememberedMapping,
  sourceSheetOptions,
  stripImportQuery,
} from '../src/components/importTable.ts'

function createMemoryStorage() {
  const map = new Map()
  return {
    map,
    read: (key) => (map.has(key) ? map.get(key) : null),
    write: (key, value) => {
      if (value === null) map.delete(key)
      else map.set(key, value)
      return true
    },
  }
}

// ---------- 1. 预览地址拼接 ----------

test('buildPreviewUrl：带查询串照保留，只替换路径末尾的 /import', () => {
  assert.equal(buildPreviewUrl('/api/materials/import'), '/api/materials/import-preview')
  assert.equal(
    buildPreviewUrl('/api/suppliers/import?status=ACTIVE'),
    '/api/suppliers/import-preview?status=ACTIVE',
  )
  assert.equal(
    buildPreviewUrl('/api/orders/import?companyId=1&orderType=FIRST&from=/import'),
    '/api/orders/import-preview?companyId=1&orderType=FIRST&from=/import',
  )
  assert.equal(
    buildPreviewUrl('/api/import/batch/import?a=1#frag'),
    '/api/import/batch/import-preview?a=1#frag',
  )
  assert.equal(
    buildPreviewUrl('/api/fg-docs/42/items/import'),
    '/api/fg-docs/42/items/import-preview',
  )
  assert.equal(stripImportQuery('/api/suppliers/import?status=ACTIVE'), '/api/suppliers/import')
})

// ---------- 2. 问题标回格子（有 sheet、row = 0、column 对不上字段） ----------

test('indexImportIssues：按 sheet / row / column 正确落到格子、行号、整表和全局', () => {
  const sheets = [
    {
      name: '物料信息',
      sourceSheet: '物料主表',
      fields: [
        { name: '物料编码', required: true, kind: 'text', options: [] },
        { name: '物料名称', required: true, kind: 'text', options: [] },
      ],
      rows: [
        { row: 2, cells: { 物料编码: 'M01', 物料名称: '棉布' } },
        { row: 3, cells: { 物料编码: 'M01', 物料名称: '涤纶' } },
      ],
    },
    {
      name: 'SKU',
      sourceSheet: 'SKU明细',
      fields: [
        { name: '物料编码', required: true, kind: 'text', options: [] },
        { name: '颜色', required: true, kind: 'text', options: [] },
      ],
      rows: [{ row: 4, cells: { 物料编码: 'M01', 颜色: '红' } }],
    },
  ]

  const issues = [
    { sheet: '物料信息', row: 2, column: '物料编码', message: '编码已存在' },
    { sheet: '物料信息', row: 3, column: '', message: '整行与第 2 行重复' },
    { sheet: '物料信息', row: 3, column: '不存在的字段', message: '格式异常' },
    { sheet: '物料信息', row: 0, message: '缺少必填列：分类' },
    { sheet: 'SKU', row: 4, column: '颜色', message: '颜色未建档' },
    { row: 0, message: '文件里没有可导入的有效工作表' },
  ]

  const idx = indexImportIssues(sheets, issues)

  // 有 sheet + 合法 column -> 标在格子上
  assert.deepEqual(getCellIssues(idx, '物料信息', 2, '物料编码'), ['编码已存在'])
  assert.deepEqual(getCellIssues(idx, 'SKU', 4, '颜色'), ['颜色未建档'])
  assert.deepEqual(getCellIssues(idx, '物料信息', 2, '物料名称'), [])

  // column 为空或对不上字段 -> 标在行号上
  assert.deepEqual(getRowIssues(idx, '物料信息', 3), ['整行与第 2 行重复', '不存在的字段：格式异常'])
  assert.equal(rowHasIssue(idx, '物料信息', 2), true)
  assert.equal(rowHasIssue(idx, '物料信息', 3), true)
  assert.equal(countSheetProblemRows(idx, '物料信息', sheets[0].rows), 2)

  // row = 0 带 sheet -> 该表上方；多表里没带 sheet -> 全局上方
  assert.equal(idx.bySheet['物料信息'].sheetIssues.length, 1)
  assert.equal(idx.bySheet['物料信息'].sheetIssues[0].message, '缺少必填列：分类')
  assert.equal(idx.globalIssues.length, 1)
  assert.equal(idx.globalIssues[0].message, '文件里没有可导入的有效工作表')
  assert.equal(countTotalIssues(idx), 6)

  // 格子改过以后去掉它的红标，不影响别的格子；删行后去掉该行问题
  const afterEdit = clearCellIssues(idx, '物料信息', 2, '物料编码')
  assert.deepEqual(getCellIssues(afterEdit, '物料信息', 2, '物料编码'), [])
  assert.equal(rowHasIssue(afterEdit, '物料信息', 2), false)
  assert.equal(countTotalIssues(afterEdit), 5)

  const afterDel = removeRowIssues(afterEdit, '物料信息', 3)
  assert.deepEqual(getRowIssues(afterDel, '物料信息', 3), [])
  assert.equal(countTotalIssues(afterDel), 3)
})

test('indexImportIssues：单表导入（name 为 null）不要求 issue 带 sheet', () => {
  const sheets = [
    {
      name: null,
      sourceSheet: 'Sheet1',
      fields: [{ name: '款号', required: true, kind: 'text', options: [] }],
      rows: [{ row: 5, cells: { 款号: 'S001' } }],
    },
  ]
  const idx = indexImportIssues(sheets, [
    { row: 5, column: '款号', message: '款号重复' },
    { row: 0, message: '整表提示' },
  ])
  assert.deepEqual(getCellIssues(idx, '', 5, '款号'), ['款号重复'])
  assert.equal(idx.bySheet[''].sheetIssues.length, 1)
  assert.equal(idx.globalIssues.length, 0)
})

// ---------- 3. 只看有问题的行 + 翻页 + 定位第一处问题 ----------

test('filterSheetRows / paginateRows / findFirstIssueLocation：只看有问题的行与 50 行翻页', () => {
  const rows = Array.from({ length: 120 }, (_, i) => ({
    row: i + 2,
    cells: { 编码: `C${i + 1}` },
  }))
  const sheets = [
    {
      name: '主表',
      sourceSheet: 'Sheet1',
      fields: [{ name: '编码', required: true, kind: 'text', options: [] }],
      rows,
    },
  ]

  // 造 55 条分布在各处的错误（第 60、65... 行）
  const issues = []
  for (let i = 58; i < 113; i++) {
    issues.push({ sheet: '主表', row: rows[i].row, column: '编码', message: '格式错' })
  }
  const idx = indexImportIssues(sheets, issues)

  // 全部行：120 行，3 页（50 + 50 + 20）；第一处问题在下标 58 -> 第 2 页
  const allRows = filterSheetRows(rows, idx, '主表', false)
  assert.equal(allRows.length, 120)
  assert.equal(paginateRows(allRows, 1, 50).items.length, 50)
  assert.equal(paginateRows(allRows, 3, 50).items.length, 20)
  assert.equal(paginateRows(allRows, 99, 50).page, 3)

  const locAll = findFirstIssueLocation(sheets, { 主表: rows }, idx, false, 50)
  assert.deepEqual(locAll, { sheetKey: '主表', page: 2, row: 60 })

  // 只看有问题的行：55 行，2 页（50 + 5）；第一处问题在第 1 页
  const badRows = filterSheetRows(rows, idx, '主表', true)
  assert.equal(badRows.length, 55)
  const p1 = paginateRows(badRows, 1, 50)
  const p2 = paginateRows(badRows, 2, 50)
  assert.equal(p1.totalPages, 2)
  assert.equal(p1.items.length, 50)
  assert.equal(p1.items[0].row, 60)
  assert.equal(p2.items.length, 5)
  assert.equal(p2.items[4].row, 114)

  const locOnly = findFirstIssueLocation(sheets, { 主表: rows }, idx, true, 50)
  assert.deepEqual(locOnly, { sheetKey: '主表', page: 1, row: 60 })
})

// ---------- 4. 删行和改格子后拼出 ImportTableForm ----------

test('buildImportTableForm：去掉已删行、套用改过的格子、空格子不发、行号照带、附带 fields', () => {
  const sheets = [
    {
      name: '供应商',
      rows: [
        { row: 3, cells: { 供应商名称: '旧厂名', 联系电话: '13800001111', 备注: '待删' } },
        { row: 4, cells: { 供应商名称: '要删掉的行', 联系电话: '139' } },
        { row: 7, cells: { 供应商名称: '二号厂', 联系电话: '   ' } },
      ],
    },
    {
      name: '银行账户',
      rows: [],
    },
  ]

  const form = buildImportTableForm(
    sheets,
    {
      deletedBySheet: { 供应商: new Set([4]) },
      cellEditsBySheet: {
        供应商: {
          3: { 供应商名称: '新厂名', 备注: '', 联系电话: '   ', 简称: '新厂' },
          7: { 联系电话: '13600002222' },
        },
      },
    },
    { password: 'secret123' },
  )

  assert.deepEqual(form, {
    sheets: [
      {
        name: '供应商',
        rows: [
          { row: 3, cells: { 供应商名称: '新厂名', 简称: '新厂' } },
          { row: 7, cells: { 供应商名称: '二号厂', 联系电话: '13600002222' } },
        ],
      },
      {
        name: '银行账户',
        rows: [],
      },
    ],
    fields: { password: 'secret123' },
  })

  // 没有 fields 时不带 fields 键（严格 JSON）
  const formNoFields = buildImportTableForm([{ name: null, rows: [{ row: 2, cells: { 名称: 'A', 空: '' } }] }])
  assert.equal('fields' in formNoFields, false)
  assert.deepEqual(formNoFields, {
    sheets: [{ name: null, rows: [{ row: 2, cells: { 名称: 'A' } }] }],
  })
})

// ---------- 5. mapping 合并 ----------

test('extractSheetMapping & mergeSheetMapping：完整保留现对法、改配已占用列自动解绑、支持不导这一列', () => {
  const sheet = {
    fields: [
      { name: '供应商编码', required: true, kind: 'text', options: [] },
      { name: '供应商名称', required: true, kind: 'text', options: [] },
      { name: '简称', required: false, kind: 'text', options: [] },
      { name: '备注', required: false, kind: 'text', options: [] },
    ],
    columns: [
      { index: 0, header: '编号', field: '供应商编码' },
      { index: 1, header: '厂商', field: '简称' },
      { index: 2, header: '全称', field: null },
    ],
  }

  const cur = extractSheetMapping(sheet)
  assert.deepEqual(cur, {
    供应商编码: 0,
    供应商名称: null,
    简称: 1,
    备注: null,
  })

  // 把"供应商名称"改对到第 1 列（原属"简称"）："简称"自动置 null，不出现两字段抢同一列
  const reassigned = mergeSheetMapping(cur, '供应商名称', 1)
  assert.deepEqual(reassigned, {
    供应商编码: 0,
    供应商名称: 1,
    简称: null,
    备注: null,
  })

  // 选"不导这一列" -> 显式置 null
  const unmapped = mergeSheetMapping(reassigned, '供应商编码', null)
  assert.deepEqual(unmapped, {
    供应商编码: null,
    供应商名称: 1,
    简称: null,
    备注: null,
  })
})

// ---------- 6. 记住的对法：表头一样才用、不一样不用 ----------

test('记住的对法：表头签名一致且与后端不同才套用，表头不同不用，查询串忽略、账号和 host 隔离', () => {
  const storage = createMemoryStorage()
  const colsA = [
    { index: 0, header: '编号', field: '供应商编码' },
    { index: 1, header: '厂商', field: null },
    { index: 2, header: '手机', field: '联系电话' },
  ]
  const colsB = [
    { index: 0, header: '编号', field: '供应商编码' },
    { index: 1, header: '公司名', field: null },
    { index: 2, header: '手机', field: '联系电话' },
  ]
  const sigA = headerSignature(colsA)
  const sigB = headerSignature(colsB)
  assert.notEqual(sigA, sigB)
  assert.equal(headerSignature([]), '')

  // key 去掉查询串，按 host + userId 隔离
  assert.equal(
    mappingStorageKey('scm.local', '101', '/api/suppliers/import?status=ACTIVE', '供应商'),
    mappingStorageKey('scm.local', '101', '/api/suppliers/import?status=PENDING', '供应商'),
  )
  assert.notEqual(
    mappingStorageKey('scm.local', '101', '/api/suppliers/import', '供应商'),
    mappingStorageKey('scm.local', '102', '/api/suppliers/import', '供应商'),
  )

  // 保存表头 A 的对法（厂商 -> 供应商名称）
  saveRememberedMapping(
    {
      host: 'scm.local',
      userId: '101',
      importUrl: '/api/suppliers/import?status=ACTIVE',
      sheetName: '供应商',
      signature: sigA,
      mapping: { 供应商编码: 0, 供应商名称: 1, 联系电话: 2 },
    },
    storage,
  )

  // 同表头 A，且另一条查询串（?status=PENDING）命中
  const loadedA = loadRememberedMapping(
    {
      host: 'scm.local',
      userId: '101',
      importUrl: '/api/suppliers/import?status=PENDING',
      sheetName: '供应商',
      signature: sigA,
    },
    storage,
  )
  assert.deepEqual(loadedA, { 供应商编码: 0, 供应商名称: 1, 联系电话: 2 })

  // 不同表头 B 不命中
  const loadedB = loadRememberedMapping(
    {
      host: 'scm.local',
      userId: '101',
      importUrl: '/api/suppliers/import?status=ACTIVE',
      sheetName: '供应商',
      signature: sigB,
    },
    storage,
  )
  assert.equal(loadedB, null)

  // resolveRememberedOptions：后端没对上"供应商名称" -> 命中并产出重预览 options
  const fields = [
    { name: '供应商编码', required: true, kind: 'text', options: [] },
    { name: '供应商名称', required: true, kind: 'text', options: [] },
    { name: '联系电话', required: false, kind: 'text', options: [] },
  ]
  const previewDifferent = {
    sheets: [
      {
        name: '供应商',
        sourceSheet: 'Sheet1',
        otherSheets: [],
        headerRow: 1,
        optional: false,
        fields,
        columns: colsA,
        rows: [],
        skipped: [],
      },
    ],
  }
  const resolved = resolveRememberedOptions(previewDifferent, (sheet, sig) =>
    loadRememberedMapping(
      { host: 'scm.local', userId: '101', importUrl: '/api/suppliers/import', sheetName: sheet.name, signature: sig },
      storage,
    ),
  )
  assert.deepEqual(resolved, {
    options: {
      sheets: {
        供应商: {
          sourceSheet: 'Sheet1',
          mapping: { 供应商编码: 0, 供应商名称: 1, 联系电话: 2 },
        },
      },
    },
    matchedSheets: ['供应商'],
  })

  // 如果后端自己已经认成了和记住一模一样的对法 -> 返回 null，不多发一次预览
  const previewSame = {
    sheets: [
      {
        ...previewDifferent.sheets[0],
        columns: [
          { index: 0, header: '编号', field: '供应商编码' },
          { index: 1, header: '厂商', field: '供应商名称' },
          { index: 2, header: '手机', field: '联系电话' },
        ],
      },
    ],
  }
  const resolvedSame = resolveRememberedOptions(previewSame, (sheet, sig) =>
    loadRememberedMapping(
      { host: 'scm.local', userId: '101', importUrl: '/api/suppliers/import', sheetName: sheet.name, signature: sig },
      storage,
    ),
  )
  assert.equal(resolvedSame, null)
})

// ---------- 7. 列宽规则与辅助函数 ----------

test('computeColumnLayout：每列定宽 width，只留一列 minWidth 吃多余宽度', () => {
  const layout = computeColumnLayout([
    { name: '编码', required: true, kind: 'text', options: [] },
    { name: '物料名称', required: true, kind: 'text', options: [] },
    { name: '单价', required: false, kind: 'decimal', options: [] },
    { name: '交期', required: false, kind: 'date', options: [] },
    { name: '备注', required: false, kind: 'text', options: [] },
  ])
  const flexCols = layout.filter((c) => c.minWidth != null)
  const fixedCols = layout.filter((c) => c.width != null)
  assert.equal(flexCols.length, 1)
  assert.equal(flexCols[0].field.name, '物料名称')
  assert.equal(fixedCols.length, 4)
  assert.equal(layout[2].isNum, true)
  assert.equal(layout[0].isNum, false)
})

test('emptySheetMessage / sourceSheetOptions / isValidIsoDate 边界', () => {
  assert.equal(emptySheetMessage({ headerRow: 1, optional: false, sourceSheet: 'Sheet1' }), null)
  assert.equal(emptySheetMessage({ headerRow: 0, optional: false, sourceSheet: 'Sheet1' }), '文件里没认出这张表')
  assert.equal(emptySheetMessage({ headerRow: 0, optional: true, sourceSheet: null }), '文件里没有，不导')
  assert.equal(emptySheetMessage({ headerRow: 0, optional: true, sourceSheet: 'Sheet2' }), '文件里没认出这张表')

  assert.deepEqual(
    sourceSheetOptions({ sourceSheet: '主表', otherSheets: ['主表', '附表1', '附表2'] }),
    ['主表', '附表1', '附表2'],
  )
  assert.deepEqual(sourceSheetOptions({ sourceSheet: null, otherSheets: ['A', 'B'] }), ['A', 'B'])

  assert.equal(isValidIsoDate('2026-12-10'), true)
  assert.equal(isValidIsoDate('2026-02-29'), false)
  assert.equal(isValidIsoDate('2026/12/10'), false)
  assert.equal(isValidIsoDate('下周五'), false)
})
