import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { registerHooks } from 'node:module'
import { dirname, resolve } from 'node:path'
import test from 'node:test'
import { fileURLToPath, pathToFileURL } from 'node:url'
import ts from 'typescript'
import { computed, createRenderer, defineComponent, h, inject, nextTick, provide, watch } from 'vue'
import { compileScript, compileTemplate, parse } from 'vue/compiler-sfc'
import { currentReadScope } from '../src/utils/requestScope.ts'

let reworksHandler = async () => ({ list: [], total: 0 })
let reworkHandler = async () => 1
let reworkDoneHandler = async () => 1
const apiBridgeKey = '__qcReworkTestApiBridge__'
globalThis[apiBridgeKey] = {
  reworks: (params) => reworksHandler(params),
  rework: (...args) => reworkHandler(...args),
  reworkDone: (...args) => reworkDoneHandler(...args),
}

const MOCKS = {
  'element-plus': `
    export const ElMessage = { info: () => {}, warning: () => {}, error: () => {}, success: () => {} }
    export const ElMessageBox = { prompt: async () => ({ value: '' }), confirm: async () => {} }
  `,
  '@/api/quality': `
    const bridge = globalThis['${apiBridgeKey}']
    export const qcApi = {
      reworks: (params) => bridge.reworks(params),
      rework: (...args) => bridge.rework(...args),
      reworkDone: (...args) => bridge.reworkDone(...args),
    }
  `,
  '@/components/BatchBar.vue': `
    import { defineComponent } from 'vue'
    export default defineComponent({ name: 'BatchBar', props: ['rows', 'table', 'actions', 'unit', 'rowName'], emits: ['done'], setup: () => () => null })
  `,
  '@/components/FilterBar.vue': `
    import { defineComponent, h } from 'vue'
    export default defineComponent({ name: 'FilterBar', setup: (_p, { slots }) => () => h('div', { class: 'filter-bar' }, [slots.left?.(), slots.default?.()]) })
  `,
  '@/components/StatusTag.vue': `
    import { defineComponent, h } from 'vue'
    export default defineComponent({ name: 'StatusTag', props: ['tone'], setup: (_p, { slots }) => () => h('span', { class: 'status-tag' }, slots.default?.()) })
  `,
  '@/components/doc/docUtils': `
    export const reloadOnConflict = () => false
  `,
  '@/stores/user': `
    export const useUserStore = () => ({ hasPerm: () => true })
  `,
  '@/utils/request': `
    export class ApiError extends Error {
      constructor(code, message) {
        super(message)
        this.code = code
      }
    }
    export const download = async () => {}
  `,
}

function compileSfc(filePath) {
  const source = readFileSync(filePath, 'utf8')
  const { descriptor, errors } = parse(source, { filename: filePath })
  if (errors.length > 0) throw errors[0]
  const id = 'qc-rework-list-test'
  const script = compileScript(descriptor, { id, inlineTemplate: false })
  const template = compileTemplate({
    source: descriptor.template?.content ?? '',
    filename: filePath,
    id,
    compilerOptions: {
      bindingMetadata: script.bindings,
      expressionPlugins: ['typescript'],
    },
  })
  if (template.errors.length > 0) throw template.errors[0]
  const combined = `
    ${script.content.replace(/export\s+default\s+/, 'const __sfc__ = ')}
    ${template.code.replace(/export\s+function\s+render/, 'function __render__')}
    __sfc__.render = __render__
    export default __sfc__
  `
  return ts.transpileModule(combined, {
    fileName: `${filePath}.ts`,
    compilerOptions: {
      module: ts.ModuleKind.ESNext,
      target: ts.ScriptTarget.ES2022,
      verbatimModuleSyntax: false,
    },
  }).outputText
}

const srcDir = fileURLToPath(new URL('../src', import.meta.url))
registerHooks({
  resolve(specifier, context, nextResolve) {
    if (Object.hasOwn(MOCKS, specifier)) {
      return { url: `test-mock:///${encodeURIComponent(specifier)}`, format: 'module', shortCircuit: true }
    }
    if (specifier.startsWith('@/')) {
      const base = resolve(srcDir, specifier.slice(2))
      const file = existsSync(base) ? base : `${base}.ts`
      if (existsSync(file)) {
        return { url: pathToFileURL(file).href, format: file.endsWith('.ts') ? 'module-typescript' : 'module', shortCircuit: true }
      }
    }
    if (specifier.startsWith('.') && context.parentURL?.startsWith('file://')) {
      const base = resolve(dirname(fileURLToPath(context.parentURL)), specifier)
      if (existsSync(base) && base.endsWith('.vue')) {
        return { url: pathToFileURL(base).href, format: 'module', shortCircuit: true }
      }
      if (!existsSync(base) && existsSync(`${base}.ts`)) {
        return { url: pathToFileURL(`${base}.ts`).href, format: 'module-typescript', shortCircuit: true }
      }
    }
    const parentContext = context.parentURL?.startsWith('test-mock:///')
      ? { ...context, parentURL: import.meta.url }
      : context
    return nextResolve(specifier, parentContext)
  },
  load(url, context, nextLoad) {
    if (url.startsWith('test-mock:///')) {
      const key = decodeURIComponent(url.slice('test-mock:///'.length))
      return { format: 'module', source: MOCKS[key], shortCircuit: true }
    }
    if (url.startsWith('file://') && url.endsWith('.vue')) {
      return { format: 'module', source: compileSfc(fileURLToPath(url)), shortCircuit: true }
    }
    return nextLoad(url, context)
  },
})

const { default: QcReworkList } = await import('../src/views/quality/inspection/QcReworkList.vue')
const { ApiError } = await import('@/utils/request')

function createNode(tag) {
  return { tag, props: {}, children: [], text: '', parent: null }
}

const renderer = createRenderer({
  patchProp(el, key, _prev, next) {
    el.props[key] = next
  },
  insert(child, parent, anchor = null) {
    if (child.parent) {
      const idx = child.parent.children.indexOf(child)
      if (idx >= 0) child.parent.children.splice(idx, 1)
    }
    child.parent = parent
    if (anchor) {
      const idx = parent.children.indexOf(anchor)
      if (idx >= 0) {
        parent.children.splice(idx, 0, child)
        return
      }
    }
    parent.children.push(child)
  },
  remove(child) {
    if (!child.parent) return
    const idx = child.parent.children.indexOf(child)
    if (idx >= 0) child.parent.children.splice(idx, 1)
    child.parent = null
  },
  createElement: (tag) => createNode(tag),
  createText: (text) => ({ tag: '#text', props: {}, children: [], text: String(text), parent: null }),
  createComment: (text) => ({ tag: '#comment', props: {}, children: [], text: String(text), parent: null }),
  setText(node, text) { node.text = String(text) },
  setElementText(node, text) { node.children = []; node.text = String(text) },
  parentNode: (node) => node.parent,
  nextSibling(node) {
    if (!node.parent) return null
    const idx = node.parent.children.indexOf(node)
    return idx >= 0 ? (node.parent.children[idx + 1] ?? null) : null
  },
})

function collectText(node) {
  if (!node || node.tag === '#comment') return ''
  if (node.tag === '#text') return node.text
  return (node.text || '') + node.children.map(collectText).join('')
}

function findNodes(node, predicate, out = []) {
  if (!node) return out
  if (predicate(node)) out.push(node)
  for (const child of node.children ?? []) findNodes(child, predicate, out)
  return out
}

function deferred() {
  let resolveFn
  let rejectFn
  const promise = new Promise((res, rej) => {
    resolveFn = res
    rejectFn = rej
  })
  return { promise, resolve: resolveFn, reject: rejectFn }
}

async function flush() {
  for (let i = 0; i < 4; i++) {
    await Promise.resolve()
    await nextTick()
  }
}

function makeRow(id, reworkTime = null) {
  return {
    id: String(id),
    no: `QC-${id}`,
    companyId: 'c1',
    companyName: '主公司',
    kind: 'FINAL',
    invDocId: null,
    prdReceiptId: `r-${id}`,
    prdOrderId: `o-${id}`,
    prdOrderKind: 'OUTSOURCE',
    prdOrderNo: `PO-${id}`,
    sourceNo: `RC-${id}`,
    attemptNo: 1,
    partnerId: 'p1',
    partnerCode: 'F01',
    partnerName: '一厂',
    productLine: null,
    targetDesc: `货品 ${id}`,
    lotQty: 100,
    unit: 'PIECE',
    inspectDate: '2026-12-17',
    sampleQty: 20,
    defectQty: 3,
    acceptQty: 17,
    result: 'FAIL',
    defectTypes: [],
    note: '线头',
    reworkNote: reworkTime ? '拉回返修' : null,
    reworkBy: reworkTime ? 'u1' : null,
    reworkByName: reworkTime ? '张三' : null,
    reworkTime,
    reworkDoneBy: null,
    reworkDoneByName: null,
    reworkDoneTime: null,
    deductionId: null,
    deductStatementNo: null,
    photos: [],
    version: 1,
    createBy: 'u1',
    inspectorName: '张三',
    createTime: '2026-12-17 09:00:00',
  }
}

const ROW_KEY = Symbol('row')

function mountReworkList() {
  const requests = []
  reworksHandler = (params) => {
    const d = deferred()
    const entry = { params: { ...params }, signal: currentReadScope()?.signal, ...d }
    requests.push(entry)
    return d.promise
  }

  const state = {
    status: undefined,
    segmentOptions: [],
    setStatus: null,
    setStatusWithoutChange: null,
    rows: [],
    loading: false,
    clearSelectionCalls: 0,
    page: 1,
    total: 0,
    setPage: null,
    emitSelection: null,
  }

  const ElSegmented = defineComponent({
    name: 'ElSegmented',
    props: { modelValue: String, options: Array },
    emits: ['update:modelValue', 'change'],
    setup(props, { emit }) {
      state.setStatus = (val) => {
        emit('update:modelValue', val)
        emit('change', val)
      }
      state.setStatusWithoutChange = (val) => {
        emit('update:modelValue', val)
      }
      return () => {
        state.status = props.modelValue
        state.segmentOptions = props.options ?? []
        return h('div', { class: 'el-segmented' })
      }
    },
  })

  const RowScope = defineComponent({
    name: 'RowScope',
    props: { row: Object },
    setup(props, { slots }) {
      provide(ROW_KEY, () => props.row)
      return () => h('div', { class: 'table-row', 'data-id': props.row?.id }, slots.default?.())
    },
  })

  const ElTable = defineComponent({
    name: 'ElTable',
    props: { data: { type: Array, default: () => [] } },
    emits: ['selection-change'],
    setup(props, { slots, expose, emit }) {
      expose({
        clearSelection: () => { state.clearSelectionCalls += 1 },
        toggleRowSelection: () => {},
      })
      state.emitSelection = (rows) => emit('selection-change', rows)
      return () => {
        state.rows = props.data ?? []
        const body = state.rows.length > 0
          ? state.rows.map((row) => h(RowScope, { key: row.id, row }, () => slots.default?.()))
          : [h('div', { class: 'table-empty' }, slots.empty?.())]
        return h('div', { class: 'el-table' }, body)
      }
    },
  })

  const ElTableColumn = defineComponent({
    name: 'ElTableColumn',
    props: { label: String, prop: String, type: String },
    setup(props, { slots }) {
      const getRow = inject(ROW_KEY, null)
      return () => {
        const row = getRow?.()
        if (!row) return null
        if (slots.default) return h('div', { class: 'table-cell', 'data-col': props.label }, slots.default({ row }))
        return h('div', { class: 'table-cell', 'data-col': props.label }, props.prop ? String(row[props.prop] ?? '') : '')
      }
    },
  })

  const ElButton = defineComponent({
    name: 'ElButton',
    emits: ['click'],
    setup(_props, { slots, emit, attrs }) {
      return () => h('button', { ...attrs, onClick: () => emit('click') }, slots.default?.())
    },
  })

  const ElPagination = defineComponent({
    name: 'ElPagination',
    props: { currentPage: Number, pageSize: Number, total: Number },
    emits: ['update:currentPage', 'update:pageSize'],
    setup(props, { emit }) {
      state.setPage = (p) => emit('update:currentPage', p)
      // 模拟 Element Plus pagination.mjs:252：总页数变小时自动把当前页拉回最后一页
      const pageCount = computed(() => Math.max(1, Math.ceil((props.total ?? 0) / (props.pageSize ?? 20))))
      watch(pageCount, (val) => {
        if ((props.currentPage ?? 1) > val) emit('update:currentPage', val)
      })
      return () => {
        state.page = props.currentPage ?? 1
        state.total = props.total ?? 0
        return h('div', { class: 'el-pagination' })
      }
    },
  })

  const RouterLink = defineComponent({
    name: 'RouterLink',
    props: { to: [String, Object] },
    setup(_props, { slots }) {
      return () => h('a', {}, slots.default?.())
    },
  })

  const root = createNode('root')
  let exposed = null
  const Host = defineComponent({
    setup() {
      return () => h(QcReworkList, { ref: (inst) => { exposed = inst } })
    },
  })
  const app = renderer.createApp(Host)
  app.directive('loading', {
    mounted(_el, binding) { state.loading = Boolean(binding.value) },
    updated(_el, binding) { state.loading = Boolean(binding.value) },
  })
  app.component('ElSegmented', ElSegmented)
  app.component('ElTable', ElTable)
  app.component('ElTableColumn', ElTableColumn)
  app.component('ElButton', ElButton)
  app.component('ElPagination', ElPagination)
  app.component('RouterLink', RouterLink)
  app.mount(root)

  const tableButtons = () => {
    const table = findNodes(root, (n) => n.props.class === 'el-table')[0]
    return findNodes(table, (n) => n.tag === 'button')
  }
  const rowButtons = () => {
    const rows = findNodes(root, (n) => n.props.class === 'table-row')
    return rows.flatMap((r) => findNodes(r, (n) => n.tag === 'button').map((b) => collectText(b).trim()))
  }
  const emptyText = () => {
    const empty = findNodes(root, (n) => n.props.class === 'table-empty')[0]
    return empty ? collectText(empty).trim() : ''
  }
  const paginationVisible = () => findNodes(root, (n) => String(n.props.class ?? '').includes('el-pagination')).length > 0
  const segmentLabels = () => state.segmentOptions.map((o) => o.label)
  const clickRetry = async () => {
    const btn = tableButtons().find((b) => collectText(b).trim() === '重试')
    assert.ok(btn, '应显示「重试」按钮')
    btn.props.onClick()
    await flush()
  }

  return {
    state,
    requests,
    rowButtons,
    emptyText,
    paginationVisible,
    segmentLabels,
    clickRetry,
    reload: () => exposed.reload(),
    unmount: () => app.unmount(),
  }
}

test('issue #32 验收：待安排切到返修中失败后清空行、总数与段计数并显示重试，重试成功恢复', async () => {
  const vm = mountReworkList()
  assert.equal(vm.requests.length, 2)
  assert.deepEqual(vm.requests[0].params, { status: 'PENDING', page: 1, size: 20 })
  assert.deepEqual(vm.requests[1].params, { status: 'REWORKING', page: 1, size: 1 })

  // 1. 待安排第一页成功：ID 100、reworkTime 空、总数 3
  vm.requests[0].resolve({ list: [makeRow('100', null)], total: 3 })
  vm.requests[1].resolve({ list: [], total: 1 })
  await flush()

  assert.equal(vm.state.status, 'PENDING')
  assert.deepEqual(vm.state.rows.map((r) => r.id), ['100'])
  assert.equal(vm.state.total, 3)
  assert.equal(vm.state.loading, false)
  assert.deepEqual(vm.rowButtons(), ['返修'])
  assert.deepEqual(vm.segmentLabels(), ['待安排 3', '返修中 1'])

  // 2. 切到返修中：一切换就清空行、总数、勾选并进入加载中
  const prevClear = vm.state.clearSelectionCalls
  vm.state.setStatus('REWORKING')
  await flush()
  assert.equal(vm.state.status, 'REWORKING')
  assert.deepEqual(vm.state.rows, [])
  assert.equal(vm.state.total, 0)
  assert.equal(vm.state.loading, true)
  assert.ok(vm.state.clearSelectionCalls > prevClear)
  assert.equal(vm.requests.length, 4)
  assert.deepEqual(vm.requests[2].params, { status: 'REWORKING', page: 1, size: 20 })
  assert.deepEqual(vm.requests[3].params, { status: 'PENDING', page: 1, size: 1 })

  // 当前页失败、计数成功
  vm.requests[2].reject(new ApiError(500, '查询返修中失败'))
  vm.requests[3].resolve({ list: [], total: 3 })
  await flush()

  assert.equal(vm.state.status, 'REWORKING')
  assert.equal(vm.state.loading, false)
  assert.deepEqual(vm.state.rows, [])
  assert.equal(vm.paginationVisible(), false)
  assert.deepEqual(vm.rowButtons(), [])
  assert.ok(vm.emptyText().includes('没取到「返修中」的回货'))
  assert.deepEqual(vm.segmentLabels(), ['待安排 3', '返修中'])

  // 3. 点击重试成功：ID 101、reworkTime 有值、总数 1
  await vm.clickRetry()
  assert.equal(vm.requests.length, 6)
  vm.requests[4].resolve({ list: [makeRow('101', '2026-12-17 10:00:00')], total: 1 })
  vm.requests[5].resolve({ list: [], total: 3 })
  await flush()

  assert.equal(vm.state.status, 'REWORKING')
  assert.equal(vm.state.loading, false)
  assert.deepEqual(vm.state.rows.map((r) => r.id), ['101'])
  assert.equal(vm.paginationVisible(), true)
  assert.equal(vm.state.total, 1)
  assert.deepEqual(vm.rowButtons(), ['返修完成'])
  assert.deepEqual(vm.segmentLabels(), ['待安排 3', '返修中 1'])

  vm.unmount()
})

test('issue #32 验收：反向从返修中切到待安排失败后清空行、总数与段计数，无返修完成按钮且可重试恢复', async () => {
  const vm = mountReworkList()
  vm.requests[0].resolve({ list: [makeRow('100', null)], total: 3 })
  vm.requests[1].resolve({ list: [], total: 2 })
  await flush()

  vm.state.setStatus('REWORKING')
  await flush()
  vm.requests[2].resolve({ list: [makeRow('101', '2026-12-17 10:00:00')], total: 2 })
  vm.requests[3].resolve({ list: [], total: 3 })
  await flush()
  assert.deepEqual(vm.rowButtons(), ['返修完成'])

  // 切回待安排，当前页失败、返修中计数成功
  vm.state.setStatus('PENDING')
  await flush()
  vm.requests[4].reject(new ApiError(500, '查询待安排失败'))
  vm.requests[5].resolve({ list: [], total: 2 })
  await flush()

  assert.equal(vm.state.status, 'PENDING')
  assert.equal(vm.state.loading, false)
  assert.deepEqual(vm.state.rows, [])
  assert.equal(vm.paginationVisible(), false)
  assert.deepEqual(vm.rowButtons(), [])
  assert.ok(vm.emptyText().includes('没取到「待安排」的回货'))
  assert.deepEqual(vm.segmentLabels(), ['待安排', '返修中 2'])

  await vm.clickRetry()
  vm.requests[6].resolve({ list: [makeRow('100', null)], total: 3 })
  vm.requests[7].resolve({ list: [], total: 2 })
  await flush()

  assert.deepEqual(vm.state.rows.map((r) => r.id), ['100'])
  assert.equal(vm.state.total, 3)
  assert.deepEqual(vm.rowButtons(), ['返修'])
  assert.deepEqual(vm.segmentLabels(), ['待安排 3', '返修中 2'])

  vm.unmount()
})

test('issue #32 验收：在第 3 页切换状态只发一次第 1 页请求，且第 3 页晚到响应不覆盖', async () => {
  const vm = mountReworkList()
  vm.requests[0].resolve({ list: [makeRow('1', null)], total: 100 })
  vm.requests[1].resolve({ list: [], total: 5 })
  await flush()

  // 翻到第 3 页（保持挂起）
  vm.state.setPage(3)
  await flush()
  assert.equal(vm.requests.length, 4)
  assert.deepEqual(vm.requests[2].params, { status: 'PENDING', page: 3, size: 20 })

  // 在第 3 页切到返修中
  vm.state.setStatus('REWORKING')
  assert.equal(vm.state.loading, true)
  assert.equal(vm.requests[2].signal.aborted, true)
  assert.equal(vm.requests[3].signal.aborted, true)
  await flush()

  assert.equal(vm.state.page, 1)
  assert.deepEqual(vm.state.rows, [])
  assert.equal(vm.state.total, 0)
  // 只发了一次第 1 页的列表请求 + 一次另一状态计数请求
  assert.equal(vm.requests.length, 6)
  assert.deepEqual(vm.requests[4].params, { status: 'REWORKING', page: 1, size: 20 })
  assert.deepEqual(vm.requests[5].params, { status: 'PENDING', page: 1, size: 1 })

  // 第 3 页晚到响应不能覆盖，也不能关掉新请求的 loading
  vm.requests[2].resolve({ list: [makeRow('301', null)], total: 100 })
  vm.requests[3].resolve({ list: [], total: 99 })
  await flush()
  assert.deepEqual(vm.state.rows, [])
  assert.equal(vm.state.total, 0)
  assert.equal(vm.state.loading, true)

  // 返修中第 1 页成功
  vm.requests[4].resolve({ list: [makeRow('501', '2026-12-17 11:00:00')], total: 5 })
  vm.requests[5].resolve({ list: [], total: 100 })
  await flush()
  assert.deepEqual(vm.state.rows.map((r) => r.id), ['501'])
  assert.equal(vm.state.total, 5)
  assert.equal(vm.state.loading, false)
  assert.deepEqual(vm.rowButtons(), ['返修完成'])

  vm.unmount()
})

test('issue #32 验收：快速连续切换待安排 → 返修中 → 待安排，返修中响应最后到达不覆盖', async () => {
  const vm = mountReworkList()
  vm.requests[0].resolve({ list: [makeRow('1', null)], total: 1 })
  vm.requests[1].resolve({ list: [], total: 1 })
  await flush()

  // 待安排 → 返修中
  vm.state.setStatus('REWORKING')
  await flush()
  const reworkingPage = vm.requests[2]
  const reworkingOther = vm.requests[3]

  // 返修中 → 待安排
  vm.state.setStatus('PENDING')
  await flush()
  const pendingPage = vm.requests[4]
  const pendingOther = vm.requests[5]
  assert.equal(reworkingPage.signal.aborted, true)

  // 第二次待安排先返回
  pendingPage.resolve({ list: [makeRow('200', null)], total: 5 })
  pendingOther.resolve({ list: [], total: 2 })
  await flush()
  assert.deepEqual(vm.state.rows.map((r) => r.id), ['200'])
  assert.equal(vm.state.total, 5)

  // 返修中最后才到，不能覆盖待安排
  reworkingPage.resolve({ list: [makeRow('999', '2026-12-17 12:00:00')], total: 9 })
  reworkingOther.resolve({ list: [], total: 88 })
  await flush()
  assert.equal(vm.state.status, 'PENDING')
  assert.deepEqual(vm.state.rows.map((r) => r.id), ['200'])
  assert.equal(vm.state.total, 5)
  assert.deepEqual(vm.rowButtons(), ['返修'])
  assert.deepEqual(vm.segmentLabels(), ['待安排 5', '返修中 2'])

  vm.unmount()
})

test('issue #32 验收：仅另一状态计数失败时当前列表照常显示，另一段不留旧数字', async () => {
  const vm = mountReworkList()
  vm.requests[0].resolve({ list: [makeRow('100', null)], total: 3 })
  vm.requests[1].resolve({ list: [], total: 4 })
  await flush()
  assert.deepEqual(vm.segmentLabels(), ['待安排 3', '返修中 4'])

  // 刷新：当前列表成功，另一状态计数失败
  const p = vm.reload()
  vm.requests[2].resolve({ list: [makeRow('100', null)], total: 3 })
  vm.requests[3].reject(new ApiError(500, '计数接口失败'))
  await p
  await flush()

  assert.equal(vm.state.status, 'PENDING')
  assert.equal(vm.state.loading, false)
  assert.deepEqual(vm.state.rows.map((r) => r.id), ['100'])
  assert.equal(vm.state.total, 3)
  assert.deepEqual(vm.rowButtons(), ['返修'])
  assert.deepEqual(vm.segmentLabels(), ['待安排 3', '返修中'])

  vm.unmount()
})

test('issue #32 验收：兜底——状态与行归属或 reworkTime 不匹配时不显示行与操作按钮', async () => {
  const vm = mountReworkList()
  // 待安排下如果后端误返回带 reworkTime 的行，不渲染任何操作按钮
  vm.requests[0].resolve({
    list: [makeRow('100', null), makeRow('102', '2026-12-17 09:30:00')],
    total: 2,
  })
  vm.requests[1].resolve({ list: [], total: 0 })
  await flush()
  assert.deepEqual(vm.rowButtons(), ['返修'])

  // 即使状态绕过 change 直接变化，rowsStatus 不匹配也不显示旧行与旧总数
  vm.state.setStatusWithoutChange('REWORKING')
  await flush()
  assert.deepEqual(vm.state.rows, [])
  assert.equal(vm.state.total, 0)
  assert.deepEqual(vm.rowButtons(), [])

  // 返修中下如果误返回 reworkTime 为空的行，也不渲染操作按钮
  vm.state.setStatus('REWORKING')
  await flush()
  vm.requests[2].resolve({
    list: [makeRow('101', '2026-12-17 10:00:00'), makeRow('103', null)],
    total: 2,
  })
  vm.requests[3].resolve({ list: [], total: 0 })
  await flush()
  assert.deepEqual(vm.rowButtons(), ['返修完成'])

  vm.unmount()
})

test('issue #32 验收：待安排第 3 页刷新失败时隐藏分页且不自动拉回第 1 页，重试仍取第 3 页', async () => {
  const vm = mountReworkList()
  vm.requests[0].resolve({ list: [makeRow('1', null)], total: 100 })
  vm.requests[1].resolve({ list: [], total: 2 })
  await flush()

  // 翻到第 3 页并成功
  vm.state.setPage(3)
  await flush()
  assert.deepEqual(vm.requests[2].params, { status: 'PENDING', page: 3, size: 20 })
  vm.requests[2].resolve({ list: [makeRow('30', null)], total: 100 })
  vm.requests[3].resolve({ list: [], total: 2 })
  await flush()
  assert.equal(vm.paginationVisible(), true)
  assert.equal(vm.state.page, 3)

  // 同状态第 3 页调 reload()（等同切回页签）并失败
  const p = vm.reload()
  assert.equal(vm.requests.length, 6)
  assert.deepEqual(vm.requests[4].params, { status: 'PENDING', page: 3, size: 20 })
  vm.requests[4].reject(new ApiError(500, '第 3 页刷新失败'))
  vm.requests[5].resolve({ list: [], total: 2 })
  await p
  await flush()

  // 只发了这一次请求，没有被 el-pagination 拉回第 1 页再请求
  assert.equal(vm.requests.length, 6)
  assert.equal(vm.paginationVisible(), false)
  assert.equal(vm.state.page, 3)
  assert.deepEqual(vm.state.rows, [])
  assert.ok(vm.emptyText().includes('没取到「待安排」的回货'))

  // 点重试仍请求第 3 页，成功后分页恢复且当前页是 3
  await vm.clickRetry()
  assert.equal(vm.requests.length, 8)
  assert.deepEqual(vm.requests[6].params, { status: 'PENDING', page: 3, size: 20 })
  vm.requests[6].resolve({ list: [makeRow('31', null)], total: 100 })
  vm.requests[7].resolve({ list: [], total: 2 })
  await flush()

  assert.equal(vm.paginationVisible(), true)
  assert.equal(vm.state.page, 3)
  assert.equal(vm.state.total, 100)
  assert.deepEqual(vm.state.rows.map((r) => r.id), ['31'])
  assert.deepEqual(vm.rowButtons(), ['返修'])

  vm.unmount()
})
