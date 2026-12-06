import assert from 'node:assert/strict'
import test from 'node:test'
import {
  availableStockDocTypes,
  buildMovementDrill,
  buildSummaryDrill,
  prepareStockDocDraft,
} from '../src/views/inventory/stock/stockHelpers.ts'
import {
  applyBatchPriceToLine,
  countLinesNeedingPriceReason,
  filterReorderRows,
} from '../src/views/purchase/purchaseHelpers.ts'
import {
  canDeleteDeduction,
  canEditCompareNote,
  canStatementRowAction,
  filterStatementItems,
  isMissingStatementPrice,
} from '../src/views/settle/settleHelpers.ts'
import {
  canAuditSupplier,
  canDeleteSupplier,
  canSubmitSupplier,
} from '../src/views/supplier/supplier/supplierBatch.ts'
import { buildSkuPatchForm } from '../src/views/basic/material/skuBatch.ts'
import {
  buildCarryForwardCapacityForm,
  canCarryForwardCapacity,
} from '../src/views/production/capacity/capacityBatch.ts'
import { computeTodoMore, resolveExpandedTodoGroup } from '../src/views/home/homeTodo.ts'
import {
  canBatchAddRoles,
  canBatchRemoveRoles,
  canBatchSetDepts,
  collectDeptNames,
  excludeRoleIds,
  formatCreateRoleAssignFailMessage,
  mergeRoleIds,
  sameIdSet,
} from '../src/views/system/user/userBatch.ts'
import {
  matchesMenuNode,
  resolveCopiedMenuLeafKeys,
  withViewLeaf,
} from '../src/views/system/role/roleMenuTree.ts'
import {
  canVoidContractRow,
  contractDownloadName,
} from '../src/views/contract/contract/contractBatch.ts'

// ---------- #10 库存页批量建单与报表钻取 ----------

test('#10 availableStockDocTypes 按仓库类型列出可手工新建的单据入口', () => {
  assert.deepEqual(availableStockDocTypes([]), [])
  assert.deepEqual(availableStockDocTypes([{ warehouseType: 'MATERIAL' }]), ['TRANSFER', 'OTHER_OUT'])
  assert.deepEqual(availableStockDocTypes([{ warehouseType: 'FACTORY' }]), ['TRANSFER', 'RETURN_IN'])
  assert.deepEqual(
    availableStockDocTypes([{ warehouseType: 'MATERIAL' }, { warehouseType: 'FACTORY' }]),
    ['TRANSFER', 'OTHER_OUT', 'RETURN_IN'],
  )
})

test('#10 prepareStockDocDraft 拦截跨仓与不匹配的仓库类型，同仓去重带料', () => {
  const rowA = {
    warehouseId: 'wh-1',
    warehouseType: 'MATERIAL',
    materialSkuId: 'sku-1',
    skuCode: 'M01-BK',
    materialName: '斜纹棉',
    colorName: '黑色',
    spec: '150cm',
    stockUnit: 'M',
    qty: 80,
  }
  const rowB = { ...rowA, materialSkuId: 'sku-2', skuCode: 'M01-WH', colorName: '白色', qty: 45 }
  const rowOtherWh = { ...rowB, warehouseId: 'wh-2' }
  const rowFactory = { ...rowA, warehouseId: 'wh-f1', warehouseType: 'FACTORY' }

  const diffWh = prepareStockDocDraft([rowA, rowOtherWh], 'TRANSFER')
  assert.equal(diffWh.ok, false)
  assert.equal(diffWh.message, '只能同一个仓')

  const wrongTypeOut = prepareStockDocDraft([rowFactory], 'OTHER_OUT')
  assert.equal(wrongTypeOut.ok, false)
  assert.match(wrongTypeOut.message, /物料仓/)

  const wrongTypeRet = prepareStockDocDraft([rowA], 'RETURN_IN')
  assert.equal(wrongTypeRet.ok, false)
  assert.match(wrongTypeRet.message, /工厂仓/)

  const ok = prepareStockDocDraft([rowA, rowB, rowA], 'TRANSFER')
  assert.equal(ok.ok, true)
  assert.equal(ok.draft.fromWarehouseId, 'wh-1')
  assert.deepEqual(
    ok.draft.items.map((i) => ({ id: i.materialSkuId, stock: i.fromStockQty })),
    [
      { id: 'sku-1', stock: 80 },
      { id: 'sku-2', stock: 45 },
    ],
  )
})

test('#10 buildSummaryDrill / buildMovementDrill 保留筛选条件', () => {
  assert.deepEqual(buildSummaryDrill({ skuCode: 'M01-BK' }, 'detail', true), {
    keyword: 'M01-BK',
    whType: '',
    warehouseId: undefined,
    includeZero: true,
  })
  assert.deepEqual(buildSummaryDrill({ skuCode: 'M01-BK' }, 'logs'), {
    keyword: 'M01-BK',
    warehouseId: undefined,
    dateRange: null,
  })

  const filter = { whType: 'FACTORY', warehouseId: 'wh-f1', period: ['2026-11-01', '2026-11-30'] }
  assert.deepEqual(buildMovementDrill({ skuCode: 'M01-BK' }, 'detail', filter), {
    keyword: 'M01-BK',
    whType: 'FACTORY',
    warehouseId: 'wh-f1',
    includeZero: true,
  })
  assert.deepEqual(buildMovementDrill({ skuCode: 'M01-BK' }, 'logs', filter), {
    keyword: 'M01-BK',
    warehouseId: 'wh-f1',
    dateRange: ['2026-11-01', '2026-11-30'],
  })
})

// ---------- #11 采购单批量设单价、补货单搜索与缺供应商筛 ----------

test('#11 countLinesNeedingPriceReason / applyBatchPriceToLine 按档案价判断是否需要改价原因', () => {
  const rows = [
    { price: 20, archivePrice: 20, priceChangeReason: '', priceTouched: false },
    { price: 25, archivePrice: 25, priceChangeReason: '', priceTouched: false },
    { price: null, archivePrice: null, priceChangeReason: '', priceTouched: false },
  ]
  assert.equal(countLinesNeedingPriceReason(rows, 20), 1)
  assert.equal(countLinesNeedingPriceReason(rows, 18), 2)
  assert.equal(countLinesNeedingPriceReason(rows, null), 0)

  for (const row of rows) applyBatchPriceToLine(row, 20, '  批量议价  ')
  assert.equal(rows[0].price, 20)
  assert.equal(rows[0].priceTouched, true)
  assert.equal(rows[0].priceChangeReason, '')
  assert.equal(rows[1].price, 20)
  assert.equal(rows[1].priceChangeReason, '批量议价')
  assert.equal(rows[2].price, 20)
  assert.equal(rows[2].priceChangeReason, '')
})

test('#11 filterReorderRows 支持关键字多词搜索和只看缺供应商', () => {
  const rows = [
    {
      skuCode: 'M01-BK',
      materialCode: 'M01',
      materialName: '斜纹棉',
      colorName: '黑色',
      spec: '150cm',
      defaultSupplierName: '宏达布行',
      supplierIdInput: 's1',
      supplierNameInput: '宏达布行',
    },
    {
      skuCode: 'M02-WH',
      materialCode: 'M02',
      materialName: '五金扣',
      colorName: '白色',
      spec: '18mm',
      defaultSupplierName: null,
      supplierIdInput: null,
      supplierNameInput: null,
    },
  ]
  assert.deepEqual(
    filterReorderRows(rows, { keyword: '', onlyMissingSupplier: true }).map((r) => r.skuCode),
    ['M02-WH'],
  )
  assert.deepEqual(
    filterReorderRows(rows, { keyword: '宏达 150', onlyMissingSupplier: false }).map((r) => r.skuCode),
    ['M01-BK'],
  )
  assert.deepEqual(
    filterReorderRows(rows, { keyword: '18mm', onlyMissingSupplier: true }).map((r) => r.skuCode),
    ['M02-WH'],
  )
})

// ---------- #12 & B 对账明细筛、比对勾选、扣款可删、对账单批量动作 ----------

test('#12 filterStatementItems / isMissingStatementPrice / canEditCompareNote', () => {
  const items = [
    { sourceType: 'PURCHASE_IN', price: 12, sourceNo: 'RK01', deliveryNo: 'SH01', orderNo: 'CG01', description: '斜纹棉 黑色' },
    { sourceType: 'PURCHASE_IN', price: null, sourceNo: 'RK02', deliveryNo: null, orderNo: 'CG02', description: '里布 灰色' },
    { sourceType: 'DEDUCTION', price: null, sourceNo: 'KK01', deliveryNo: null, orderNo: null, description: '延期扣款' },
  ]
  assert.equal(isMissingStatementPrice(items[0]), false)
  assert.equal(isMissingStatementPrice(items[1]), true)
  assert.equal(isMissingStatementPrice(items[2]), false)

  assert.deepEqual(
    filterStatementItems(items, { keyword: '', onlyMissingPrice: true }).map((i) => i.sourceNo),
    ['RK02'],
  )
  assert.deepEqual(
    filterStatementItems(items, { keyword: 'SH01 黑色', onlyMissingPrice: false }).map((i) => i.sourceNo),
    ['RK01'],
  )

  assert.equal(canEditCompareNote({ outcome: 'MATCH' }), false)
  assert.equal(canEditCompareNote({ outcome: 'DIFF' }), true)
  assert.equal(canEditCompareNote({ outcome: 'THEIRS_ONLY' }), true)
  assert.equal(canEditCompareNote({ outcome: 'OURS_ONLY' }), true)
})

test('#12 canDeleteDeduction 拦截已进对账单和质检来源的扣款', () => {
  assert.equal(canDeleteDeduction({ sourceType: null, statementId: null }), true)
  assert.equal(canDeleteDeduction({ sourceType: 'QC_INSPECTION', statementId: null }), false)
  assert.equal(canDeleteDeduction({ sourceType: null, statementId: 'st-1' }), false)
})

test('B canStatementRowAction 按 actions 或状态机规则判断发送/撤回/作废', () => {
  assert.equal(canStatementRowAction({ status: 'DRAFT', itemCount: 3 }, 'send'), true)
  assert.equal(canStatementRowAction({ status: 'DRAFT', itemCount: 0 }, 'send'), false)
  assert.equal(canStatementRowAction({ status: 'DRAFT', itemCount: 0 }, 'void'), true)
  assert.equal(canStatementRowAction({ status: 'SENT', itemCount: 3 }, 'withdraw'), true)
  assert.equal(canStatementRowAction({ status: 'SENT', itemCount: 3 }, 'void'), false)
  assert.equal(canStatementRowAction({ status: 'CONFIRMED', itemCount: 3 }, 'withdraw'), false)
  // 若行上携带了 actions，以 actions 为准
  assert.equal(canStatementRowAction({ status: 'DRAFT', itemCount: 3, actions: ['void'] }, 'send'), false)
  assert.equal(canStatementRowAction({ status: 'DRAFT', itemCount: 3, actions: ['void'] }, 'void'), true)
})

// ---------- #13 供应商批量、SKU 补全原字段、产能沿用上月 ----------

test('#13 supplierBatch 按状态准确过滤可提交/审批/删除的供应商', () => {
  assert.equal(canSubmitSupplier({ status: 'PENDING_ADMIT' }), true)
  assert.equal(canSubmitSupplier({ status: 'ACTIVE' }), false)
  assert.equal(canAuditSupplier({ status: 'ADMITTING' }), true)
  assert.equal(canAuditSupplier({ status: 'PENDING_ADMIT' }), false)
  assert.equal(canDeleteSupplier({ status: 'PENDING_ADMIT' }), true)
  assert.equal(canDeleteSupplier({ status: 'ACTIVE' }), true)
  assert.equal(canDeleteSupplier({ status: 'DISABLED' }), true)
  assert.equal(canDeleteSupplier({ status: 'ADMITTING' }), false)
  assert.equal(canDeleteSupplier({ status: 'BLACKLISTED' }), false)
})

test('#13 buildSkuPatchForm 仅替换目标字段并带齐其余原字段', () => {
  const sku = {
    supplierColorNo: 'C-101',
    supplierItemNo: 'S-202',
    price: 18.5,
    safetyStock: 50,
    remark: '常用色',
  }
  assert.deepEqual(buildSkuPatchForm(sku, { price: 21 }), {
    supplierColorNo: 'C-101',
    supplierItemNo: 'S-202',
    price: 21,
    safetyStock: 50,
    remark: '常用色',
  })
  assert.deepEqual(buildSkuPatchForm(sku, { safetyStock: 120 }), {
    supplierColorNo: 'C-101',
    supplierItemNo: 'S-202',
    price: 18.5,
    safetyStock: 120,
    remark: '常用色',
  })
  assert.deepEqual(buildSkuPatchForm(sku, { price: null }), {
    supplierColorNo: 'C-101',
    supplierItemNo: 'S-202',
    price: null,
    safetyStock: 50,
    remark: '常用色',
  })
})

test('#13 capacityBatch 识别本月未更新行并拼出目标月保存表单', () => {
  assert.equal(canCarryForwardCapacity({ startMonth: '2026-11' }, '2026-12'), true)
  assert.equal(canCarryForwardCapacity({ startMonth: '2026-12' }, '2026-12'), false)
  assert.deepEqual(
    buildCarryForwardCapacityForm(
      { factoryId: 'f1', categoryId: 'c1', dailyQty: 300, remark: '旺季两班' },
      '2026-12',
    ),
    { factoryId: 'f1', categoryId: 'c1', month: '2026-12', dailyQty: 300, remark: '旺季两班' },
  )
})

// ---------- #14 首页单组待办直展与「还有 N 条」 ----------

test('#14 resolveExpandedTodoGroup / computeTodoMore 单组直展并计算剩余条数', () => {
  const moreMap = {
    AUDIT: null,
    PRODUCTION_LATE: '/board?card=LATE',
    CUT_RISK: '/stock-in?tab=pending&risk=CUT',
    ARRIVAL_LATE: '/stock-in?tab=pending&risk=LATE',
    UPSTREAM: '/upstream',
    UNSCHEDULED: '/orders?unscheduled=1',
    ISSUE: '/board?card=ISSUE',
    CERT: '/suppliers?certExpiring=1',
  }
  const lateGroup = {
    key: 'PRODUCTION_LATE',
    total: 26,
    items: Array.from({ length: 20 }, (_, i) => ({
      ref: { type: 'PRODUCTION_ORDER', kind: null, id: String(i + 1), parentId: null, no: `JG${i}`, typeLabel: '加工单' },
      title: `单 ${i}`,
      sub: '已逾期',
      image: null,
    })),
  }
  const auditGroup = { ...lateGroup, key: 'AUDIT', total: 25 }

  // 仅一组待办：即使 activeKey='ALL' 也直接展开
  assert.equal(resolveExpandedTodoGroup([lateGroup], 'ALL'), lateGroup)
  assert.deepEqual(computeTodoMore(lateGroup, moreMap), { count: 6, to: '/board?card=LATE' })
  // 没有对应列表的组（AUDIT）不出死链接
  assert.equal(computeTodoMore(auditGroup, moreMap), null)
  // 全部已展示时不显示「还有 N 条」
  assert.equal(computeTodoMore({ ...lateGroup, total: 20 }, moreMap), null)
  // 多组且选 ALL 时返回 null（走每组预览）
  assert.equal(resolveExpandedTodoGroup([lateGroup, auditGroup], 'ALL'), null)
  assert.equal(resolveExpandedTodoGroup([lateGroup, auditGroup], 'PRODUCTION_LATE'), lateGroup)
})

// ---------- #15 用户批量多选与角色权限树搜索/复制 ----------

test('#15 userBatch 多选加/去角色、设部门与建档赋权失败提示', () => {
  assert.deepEqual(mergeRoleIds(['1', '2'], ['2', '3', '4']), ['1', '2', '3', '4'])
  assert.deepEqual(excludeRoleIds(['1', '2', '3'], ['2', '4']), ['1', '3'])
  assert.equal(sameIdSet(['a', 'b'], ['b', 'a']), true)
  assert.equal(sameIdSet(['a'], ['a', 'b']), false)

  const internalUser = {
    partnerId: null,
    roles: [{ id: 'r1', code: 'buyer', name: '采购' }],
    depts: [{ id: 'd1', name: '采购部', path: '采购部' }],
  }
  const factoryUser = { ...internalUser, partnerId: 'sup-1' }

  assert.equal(canBatchAddRoles(internalUser, ['r1']), false)
  assert.equal(canBatchAddRoles(internalUser, ['r1', 'r2']), true)
  assert.equal(canBatchAddRoles(factoryUser, ['r2']), false)

  assert.equal(canBatchRemoveRoles(internalUser, ['r2']), false)
  assert.equal(canBatchRemoveRoles(internalUser, ['r1', 'r2']), true)
  assert.equal(canBatchRemoveRoles(factoryUser, ['r1']), false)

  assert.equal(canBatchSetDepts(internalUser, ['d1']), false)
  assert.equal(canBatchSetDepts(internalUser, ['d1', 'd2']), true)
  assert.equal(canBatchSetDepts(factoryUser, ['d2']), false)

  const deptTree = [
    { id: 'd1', parentId: null, name: '供应链', sort: 1, userCount: 1, children: [{ id: 'd2', parentId: 'd1', name: '采购部', sort: 1, userCount: 2, children: [] }] },
  ]
  assert.deepEqual(collectDeptNames(deptTree, ['d1', 'd2']), ['供应链', '采购部'])
  assert.match(formatCreateRoleAssignFailMessage('角色已停用'), /人建好了，角色没分上，去「分配角色」再分/)
  assert.equal(formatCreateRoleAssignFailMessage(), '人建好了，角色没分上，去「分配角色」再分')
})

test('#15 roleMenuTree 搜索匹配、补查看叶子、从别的角色复制勾选集合', () => {
  const rawTree = [
    {
      id: '10',
      parentId: '0',
      name: '采购',
      type: 1,
      path: null,
      component: null,
      perms: null,
      icon: null,
      sort: 1,
      visible: true,
      status: 1,
      adminOnly: false,
      children: [
        {
          id: '11',
          parentId: '10',
          name: '采购单',
          type: 2,
          path: '/purchases',
          component: null,
          perms: 'purchase:order:list',
          icon: null,
          sort: 1,
          visible: true,
          status: 1,
          adminOnly: false,
          children: [
            {
              id: '12',
              parentId: '11',
              name: '新建',
              type: 3,
              path: null,
              component: null,
              perms: 'purchase:order:add',
              icon: null,
              sort: 1,
              visible: true,
              status: 1,
              adminOnly: false,
              children: [],
            },
            {
              id: '13',
              parentId: '11',
              name: '审核',
              type: 3,
              path: null,
              component: null,
              perms: 'purchase:order:audit',
              icon: null,
              sort: 2,
              visible: true,
              status: 1,
              adminOnly: false,
              children: [],
            },
          ],
        },
      ],
    },
  ]
  const tree = withViewLeaf(rawTree)
  assert.equal(matchesMenuNode({ name: '采购单', perms: 'purchase:order:list' }, '采购'), true)
  assert.equal(matchesMenuNode({ name: '采购单', perms: 'purchase:order:list' }, 'ORDER:LIST'), true)
  assert.equal(matchesMenuNode({ name: '采购单', perms: 'purchase:order:list' }, '对账'), false)

  // 只授了查看页面（id=11）与新建（id=12）：复制后只勾 view:11 与 12，不误勾审核 13
  assert.deepEqual(
    resolveCopiedMenuLeafKeys(tree, { allBusiness: false }, ['10', '11', '12']),
    ['view:11', '12'],
  )
  // 从「全部业务权限」角色复制：勾上全部业务叶子
  assert.deepEqual(
    resolveCopiedMenuLeafKeys(tree, { allBusiness: true }, []),
    ['view:11', '12', '13'],
  )
})

// ---------- B 合同列表下载文件名与批量作废判断 ----------

test('B contractBatch 可作废判断与下载文件名兜底', () => {
  assert.equal(canVoidContractRow({ status: 'WAIT_SIGN' }), true)
  assert.equal(canVoidContractRow({ status: 'SIGNED' }), true)
  assert.equal(canVoidContractRow({ status: 'VOIDED' }), false)
  assert.equal(contractDownloadName({ no: 'HT01', fileName: 'HT01 采购合同.xlsx' }), 'HT01 采购合同.xlsx')
  assert.equal(contractDownloadName({ no: 'HT01', fileName: null }), 'HT01.xlsx')
})
