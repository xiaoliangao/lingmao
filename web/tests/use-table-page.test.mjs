import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { registerHooks } from 'node:module'
import { dirname, resolve } from 'node:path'
import test from 'node:test'
import { fileURLToPath, pathToFileURL } from 'node:url'
import ts from 'typescript'
import { computed, createRenderer, defineComponent, h, inject, nextTick, provide, watch } from 'vue'
import { compileScript, compileTemplate, parse } from 'vue/compiler-sfc'

let statsHandler = async () => ({ list: [], total: 0 })
const bridgeKey = '__useTablePageTestBridge__'
globalThis[bridgeKey] = {
  supplierStats: (params) => statsHandler(params),
}

const MOCKS = {
  'element-plus': `
    export const ElMessage = { info: () => {}, warning: () => {}, error: () => {}, success: () => {} }
  `,
  '@/api/quality': `
    const bridge = globalThis['${bridgeKey}']
    export const qcApi = {
      supplierStats: (params) => bridge.supplierStats(params),
    }
  `,
  '@/components/DateRange.vue': `
    import { defineComponent } from 'vue'
    export default defineComponent({ name: 'DateRange', props: ['modelValue'], emits: ['update:modelValue'], setup: () => () => null })
  `,
  '@/components/FilterBar.vue': `
    import { defineComponent, h } from 'vue'
    export default defineComponent({ name: 'FilterBar', emits: ['search'], setup: (_p, { slots }) => () => h('div', { class: 'filter-bar' }, [slots.left?.(), slots.default?.()]) })
  `,
  '@/components/FilterItem.vue': `
    import { defineComponent, h } from 'vue'
    export default defineComponent({ name: 'FilterItem', props: ['label', 'text'], emits: ['clear'], setup: (_p, { slots }) => () => h('div', slots.default?.()) })
  `,
  '@/composables/useDict': `
    export const useDict = () => ({ labelOf: (v) => String(v ?? '') })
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
  const id = `test-${filePath.replace(/[^a-zA-Z0-9]/g, '-')}`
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

const { default: QcSupplierStats } = await import('../src/views/quality/inspection/QcSupplierStats.vue')
const { ApiError } = await import('@/utils/request')

function createNode(tag) {
  return { tag, props: {}, children: [], text: '', parent: null }
}

const renderer = createRenderer({
  patchProp(el, key, _prev, next) { el.props[key] = next },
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

function makeStat(id) {
  return {
    partnerId: id,
    partnerCode: `S-${id}`,
    partnerName: `供应商 ${id}`,
    inspectCount: 10,
    passCount: 9,
    failCount: 1,
    concessionCount: 0,
    sampleQty: 20,
    defectQty: 1,
    topDefects: [],
    deductAmount: 0,
  }
}

const ROW_KEY = Symbol('row')

function mountPage() {
  const requests = []
  statsHandler = (params) => {
    const d = deferred()
    requests.push({ params: { ...params }, ...d })
    return d.promise
  }
  const state = { rows: [], page: 1, total: 0, setPage: null }

  const RowScope = defineComponent({
    name: 'RowScope',
    props: { row: Object },
    setup(props, { slots }) {
      provide(ROW_KEY, () => props.row)
      return () => h('div', { class: 'table-row' }, slots.default?.())
    },
  })
  const ElTable = defineComponent({
    name: 'ElTable',
    props: { data: { type: Array, default: () => [] } },
    setup(props, { slots }) {
      return () => {
        state.rows = props.data ?? []
        const body = state.rows.length > 0
          ? state.rows.map((row) => h(RowScope, { key: row.partnerId, row }, () => slots.default?.()))
          : [h('div', { class: 'table-empty' }, slots.empty?.())]
        return h('div', { class: 'el-table' }, body)
      }
    },
  })
  const ElTableColumn = defineComponent({
    name: 'ElTableColumn',
    props: { label: String, prop: String },
    setup(props, { slots }) {
      const getRow = inject(ROW_KEY, null)
      return () => {
        const row = getRow?.()
        if (!row) return null
        return h('div', { class: 'table-cell' }, slots.default ? slots.default({ row }) : String(row[props.prop] ?? ''))
      }
    },
  })
  const ElSegmented = defineComponent({
    name: 'ElSegmented',
    props: { modelValue: String, options: Array },
    emits: ['update:modelValue', 'change'],
    setup: () => () => h('div', { class: 'el-segmented' }),
  })
  const ElButton = defineComponent({
    name: 'ElButton',
    emits: ['click'],
    setup(_p, { slots, emit, attrs }) {
      return () => h('button', { ...attrs, onClick: () => emit('click') }, slots.default?.())
    },
  })
  const ElPagination = defineComponent({
    name: 'ElPagination',
    props: { currentPage: Number, pageSize: Number, total: Number },
    emits: ['update:currentPage', 'update:pageSize'],
    setup(props, { emit }) {
      state.setPage = (p) => emit('update:currentPage', p)
      // 模拟 Element Plus：总页数变小时自动把当前页拉回最后一页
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

  const root = createNode('root')
  let exposed = null
  const app = renderer.createApp(defineComponent({
    setup: () => () => h(QcSupplierStats, { ref: (inst) => { exposed = inst } }),
  }))
  app.directive('loading', {})
  app.component('ElTable', ElTable)
  app.component('ElTableColumn', ElTableColumn)
  app.component('ElSegmented', ElSegmented)
  app.component('ElButton', ElButton)
  app.component('ElPagination', ElPagination)
  app.mount(root)

  const paginationVisible = () => findNodes(root, (n) => String(n.props.class ?? '').includes('el-pagination')).length > 0
  const emptyText = () => {
    const empty = findNodes(root, (n) => n.props.class === 'table-empty')[0]
    return empty ? collectText(empty).trim() : ''
  }
  const clickRetry = async () => {
    const btn = findNodes(root, (n) => n.tag === 'button').find((b) => collectText(b).trim() === '重试')
    assert.ok(btn, '应显示「重试」按钮')
    btn.props.onClick()
    await flush()
  }

  return { state, requests, paginationVisible, emptyText, clickRetry, reload: () => exposed.reload(), unmount: () => app.unmount() }
}

test('列表页集成（QcSupplierStats）：第 3 页刷新失败不留旧行、隐藏分页且不拉回第 1 页，重试仍取第 3 页', async () => {
  const vm = mountPage()
  assert.equal(vm.requests.length, 1)
  vm.requests[0].resolve({ list: [makeStat('1')], total: 60 })
  await flush()

  vm.state.setPage(3)
  await flush()
  assert.equal(vm.requests.length, 2)
  assert.equal(vm.requests[1].params.page, 3)
  vm.requests[1].resolve({ list: [makeStat('30')], total: 60 })
  await flush()
  assert.equal(vm.paginationVisible(), true)
  assert.equal(vm.state.page, 3)
  assert.deepEqual(vm.state.rows.map((r) => r.partnerId), ['30'])

  // 第 3 页刷新失败
  const p = vm.reload()
  assert.equal(vm.requests.length, 3)
  assert.equal(vm.requests[2].params.page, 3)
  vm.requests[2].reject(new ApiError(500, '网络异常'))
  await p
  await flush()

  assert.equal(vm.requests.length, 3)
  assert.deepEqual(vm.state.rows, [])
  assert.equal(vm.paginationVisible(), false)
  assert.ok(vm.emptyText().includes('没取到数据：网络异常'))
  assert.ok(vm.emptyText().includes('重试'))

  // 点重试：仍请求第 3 页；重试过程中分页保持隐藏
  await vm.clickRetry()
  assert.equal(vm.requests.length, 4)
  assert.equal(vm.requests[3].params.page, 3)
  assert.equal(vm.paginationVisible(), false)

  vm.requests[3].resolve({ list: [makeStat('31')], total: 60 })
  await flush()
  assert.equal(vm.requests.length, 4)
  assert.equal(vm.paginationVisible(), true)
  assert.equal(vm.state.page, 3)
  assert.equal(vm.state.total, 60)
  assert.deepEqual(vm.state.rows.map((r) => r.partnerId), ['31'])

  vm.unmount()
})
