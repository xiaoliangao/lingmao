import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { registerHooks } from 'node:module'
import { dirname, resolve } from 'node:path'
import test from 'node:test'
import { fileURLToPath, pathToFileURL } from 'node:url'
import ts from 'typescript'
import { createRenderer, defineComponent, h, nextTick } from 'vue'
import { compileScript, compileTemplate, parse } from 'vue/compiler-sfc'
import { currentReadScope } from '../src/utils/requestScope.ts'
import {
  SKU_FETCH_CONCURRENCY,
  SKU_MAX_PAGES,
  SKU_PAGE_SIZE,
  fetchAllMaterialSkus,
  filterSkuOptions,
} from '../src/components/price/priceSku.ts'

function makeSkus(materialId, count) {
  return Array.from({ length: count }, (_, i) => ({
    skuId: `${materialId}-sku-${i + 1}`,
    skuCode: `MAT-${materialId}-S${String(i + 1).padStart(5, '0')}`,
    materialId,
    materialCode: `MAT-${materialId}`,
    materialName: `物料 ${materialId}`,
    colorName: `颜色${Math.floor(i / 100) + 1}`,
    spec: `规格${(i % 100) + 1}`,
    purchaseUnit: 'METER',
    label: `颜色${Math.floor(i / 21) + 1} · 规格${(i % 21) + 1}`,
    code: `MAT-${materialId}-S${String(i + 1).padStart(5, '0')}`,
  }))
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

for (const [count, expectedPages] of [[10_000, 20], [10_001, 21], [10_100, 21], [20_000, 40]]) {
  test(`issue #33 验收：${count} 个 SKU 共请求 ${expectedPages} 页、并发不超过 4、乱序返回仍有序且可搜到末项`, async () => {
    const all = makeSkus('m1', count)
    const calls = []
    const pending = []
    let inFlight = 0
    let maxInFlight = 0
    const progressLengths = []

    const promise = fetchAllMaterialSkus(
      'm1',
      (params) => {
        calls.push(params)
        inFlight += 1
        maxInFlight = Math.max(maxInFlight, inFlight)
        assert.ok(inFlight <= SKU_FETCH_CONCURRENCY, `并发数 ${inFlight} 超过上限 ${SKU_FETCH_CONCURRENCY}`)
        const d = deferred()
        pending.push({
          page: params.page,
          finish() {
            inFlight -= 1
            const start = (params.page - 1) * params.size
            d.resolve({ list: all.slice(start, start + params.size), total: all.length })
          },
        })
        return d.promise
      },
      () => true,
      {
        onProgress(progress) {
          progressLengths.push(progress.items.length)
          assert.equal(progress.total, count)
          // 每次渐进回调都必须是严格按页序排列的前缀
          if (progress.items.length > 0) {
            assert.equal(progress.items[0].skuId, 'm1-sku-1')
            assert.equal(progress.items[progress.items.length - 1].skuId, `m1-sku-${progress.items.length}`)
          }
        },
      },
    )

    // 先放行第 1 页，再对后续批次故意按页码倒序 resolve（验证乱序返回不乱序）
    let guard = 0
    while (pending.length > 0) {
      guard += 1
      assert.ok(guard <= 500, '不应出现无限循环')
      const batch = pending.splice(0, pending.length).sort((a, b) => b.page - a.page)
      for (const item of batch) item.finish()
      await Promise.resolve()
      await Promise.resolve()
    }

    const result = await promise
    assert.ok(result)
    assert.equal(calls.length, expectedPages)
    assert.ok(maxInFlight <= 4 && maxInFlight === 4, `期望并发峰值 4，实际 ${maxInFlight}`)
    assert.equal(result.hasMore, false)
    assert.equal(result.total, count)
    assert.equal(result.items.length, count)
    assert.ok(progressLengths.length >= 2, '应在取完前渐进回调 onProgress')
    assert.equal(progressLengths[0], SKU_PAGE_SIZE)
    for (let i = 0; i < count; i++) {
      assert.equal(result.items[i].skuId, `m1-sku-${i + 1}`)
    }
    const lastCode = all[count - 1].code
    const matched = filterSkuOptions(result.items, lastCode.toLowerCase())
    assert.deepEqual(matched.map((o) => o.skuId), [`m1-sku-${count}`])
  })
}

test('issue #33 验收：50,001 个 SKU 第一轮停在 50,000 并标明未取全，「再取」后取全', async () => {
  const total = 50_001
  const requestedPages = []
  const fetchPage = async ({ materialId, page, size }) => {
    requestedPages.push(page)
    const start = (page - 1) * size
    const len = Math.max(0, Math.min(size, total - start))
    return {
      total,
      list: Array.from({ length: len }, (_, i) => ({
        skuId: `${materialId}-sku-${start + i + 1}`,
        materialId,
        label: `色 · 规 ${start + i + 1}`,
        code: `MAT-S${String(start + i + 1).padStart(5, '0')}`,
      })),
    }
  }

  const round1 = await fetchAllMaterialSkus('m1', fetchPage, () => true)
  assert.ok(round1)
  assert.equal(SKU_MAX_PAGES, 100)
  assert.equal(requestedPages.length, 100)
  assert.equal(round1.items.length, 50_000)
  assert.equal(round1.total, 50_001)
  assert.equal(round1.hasMore, true)
  assert.equal(round1.nextPage, 101)

  // 再取第二轮
  const round2 = await fetchAllMaterialSkus('m1', fetchPage, () => true, { cursor: round1 })
  assert.ok(round2)
  assert.equal(requestedPages.length, 101)
  assert.equal(requestedPages[100], 101)
  assert.equal(round2.items.length, 50_001)
  assert.equal(round2.total, 50_001)
  assert.equal(round2.hasMore, false)
  assert.equal(round2.items[50_000].skuId, 'm1-sku-50001')
  assert.deepEqual(filterSkuOptions(round2.items, 'MAT-S50001').map((o) => o.skuId), ['m1-sku-50001'])
})

for (const [count, expectedCalls] of [[0, 1], [499, 1], [500, 1], [501, 2], [525, 2]]) {
  test(`issue #33 回归：${count} 个 SKU 共请求 ${expectedCalls} 次并取全至末项`, async () => {
    const all = makeSkus('m1', count)
    const calls = []
    const result = await fetchAllMaterialSkus(
      'm1',
      async (params) => {
        calls.push(params)
        const start = (params.page - 1) * params.size
        return { list: all.slice(start, start + params.size), total: all.length }
      },
      () => true,
    )
    assert.ok(result)
    assert.equal(calls.length, expectedCalls)
    assert.ok(calls.every((c) => c.materialId === 'm1' && c.size === SKU_PAGE_SIZE && !('keyword' in c)))
    assert.equal(result.items.length, count)
    assert.equal(result.hasMore, false)
    if (count > 0) {
      assert.equal(result.items[0].skuId, 'm1-sku-1')
      assert.equal(result.items[count - 1].skuId, `m1-sku-${count}`)
    }
  })
}

test('issue #33 回归：过滤非目标物料并对跨页重复 skuId 去重', async () => {
  const result = await fetchAllMaterialSkus(
    'm1',
    async ({ page }) => {
      if (page === 1) {
        return {
          total: 501,
          list: [
            ...Array.from({ length: 499 }, (_, i) => ({ skuId: `s-${i + 1}`, materialId: 'm1' })),
            { skuId: 'other-1', materialId: 'm2' },
          ],
        }
      }
      return {
        total: 501,
        list: [
          { skuId: 's-499', materialId: 'm1' },
          { skuId: 's-500', materialId: 'm1' },
        ],
      }
    },
    () => true,
  )
  assert.ok(result)
  assert.equal(result.items.length, 500)
  assert.equal(result.hasMore, false)
  assert.equal(result.items[0].skuId, 's-1')
  assert.equal(result.items[499].skuId, 's-500')
})

test('issue #33 回归：最多请求 SKU_MAX_PAGES 页防止单轮无限拉取', async () => {
  let calls = 0
  const result = await fetchAllMaterialSkus(
    'm1',
    async ({ page }) => {
      calls += 1
      return {
        total: SKU_PAGE_SIZE * 150,
        list: Array.from({ length: SKU_PAGE_SIZE }, (_, i) => ({
          skuId: `p${page}-${i}`,
          materialId: 'm1',
        })),
      }
    },
    () => true,
  )
  assert.ok(result)
  assert.equal(calls, SKU_MAX_PAGES)
  assert.equal(result.items.length, SKU_PAGE_SIZE * SKU_MAX_PAGES)
  assert.equal(result.hasMore, true)
  assert.equal(result.nextPage, SKU_MAX_PAGES + 1)
})

test('issue #33 回归：第 1 页返回或并发途中 isCurrent 变为 false 时立即中止并返回 null', async () => {
  let current = true
  let calls = 0
  const stoppedAtPage1 = await fetchAllMaterialSkus(
    'm1',
    async ({ page }) => {
      calls += 1
      if (page === 1) current = false
      return {
        total: 1000,
        list: Array.from({ length: SKU_PAGE_SIZE }, (_, i) => ({ skuId: `p${page}-${i}`, materialId: 'm1' })),
      }
    },
    () => current,
  )
  assert.equal(calls, 1)
  assert.equal(stoppedAtPage1, null)

  // 并发中途失效
  let active = true
  const progressAfterCancel = []
  const pending = []
  const p = fetchAllMaterialSkus(
    'm1',
    ({ page }) => {
      const d = deferred()
      pending.push({ page, d })
      return d.promise
    },
    () => active,
    { onProgress: (prog) => { if (!active) progressAfterCancel.push(prog) } },
  )
  pending.shift().d.resolve({
    total: 5000,
    list: Array.from({ length: SKU_PAGE_SIZE }, (_, i) => ({ skuId: `p1-${i}`, materialId: 'm1' })),
  })
  await flush()
  assert.equal(pending.length, 4)

  active = false
  for (const item of pending.splice(0, pending.length)) {
    item.d.resolve({
      total: 5000,
      list: Array.from({ length: SKU_PAGE_SIZE }, (_, i) => ({ skuId: `p${item.page}-${i}`, materialId: 'm1' })),
    })
  }
  assert.equal(await p, null)
  assert.equal(progressAfterCancel.length, 0)
})

test('issue #33 验收：异常分页——total 一直说还有但后续页为空时停止且不循环', async () => {
  let calls = 0
  const result = await fetchAllMaterialSkus(
    'm1',
    async ({ page }) => {
      calls += 1
      if (page === 1) {
        return {
          total: 50_000,
          list: Array.from({ length: SKU_PAGE_SIZE }, (_, i) => ({ skuId: `s-${i}`, materialId: 'm1' })),
        }
      }
      return { total: 50_000, list: [] }
    },
    () => true,
  )
  assert.ok(result)
  assert.ok(calls <= 1 + SKU_FETCH_CONCURRENCY, `遇到空页应尽快停止，实际请求 ${calls} 次`)
  assert.equal(result.items.length, SKU_PAGE_SIZE)
  assert.equal(result.hasMore, false)
})

test('issue #33 验收：异常分页——total 为 NaN / 负数 / 缺失时逐页串行拉取，遇不满页或达上限停止', async () => {
  for (const badTotal of [Number.NaN, -1, undefined]) {
    let inFlight = 0
    let maxInFlight = 0
    const pages = []
    const result = await fetchAllMaterialSkus(
      'm1',
      async ({ page }) => {
        pages.push(page)
        inFlight += 1
        maxInFlight = Math.max(maxInFlight, inFlight)
        await Promise.resolve()
        inFlight -= 1
        const len = page <= 2 ? SKU_PAGE_SIZE : 12
        return {
          total: badTotal,
          list: Array.from({ length: len }, (_, i) => ({ skuId: `p${page}-${i}`, materialId: 'm1' })),
        }
      },
      () => true,
    )
    assert.ok(result)
    assert.deepEqual(pages, [1, 2, 3])
    assert.equal(maxInFlight, 1, 'total 异常时必须逐页串行')
    assert.equal(result.total, null)
    assert.equal(result.items.length, 1012)
    assert.equal(result.hasMore, false)
  }

  // total 一直 NaN 且每页都满页：停在 SKU_MAX_PAGES
  let calls = 0
  const capped = await fetchAllMaterialSkus(
    'm1',
    async ({ page }) => {
      calls += 1
      return {
        total: Number.NaN,
        list: Array.from({ length: SKU_PAGE_SIZE }, (_, i) => ({ skuId: `p${page}-${i}`, materialId: 'm1' })),
      }
    },
    () => true,
  )
  assert.ok(capped)
  assert.equal(calls, SKU_MAX_PAGES)
  assert.equal(capped.total, null)
  assert.equal(capped.items.length, SKU_PAGE_SIZE * SKU_MAX_PAGES)
  assert.equal(capped.hasMore, true)
})

test('issue #33 验收：异常分页——服务器不认 page 每页返回同样 500 条时不死循环', async () => {
  const fixedPage = Array.from({ length: SKU_PAGE_SIZE }, (_, i) => ({ skuId: `same-${i}`, materialId: 'm1' }))
  let calls = 0
  const result = await fetchAllMaterialSkus(
    'm1',
    async () => {
      calls += 1
      return { total: 500_000, list: fixedPage }
    },
    () => true,
  )
  assert.ok(result)
  assert.ok(calls <= 1 + SKU_FETCH_CONCURRENCY, `重复页应尽快停止，实际请求 ${calls} 次`)
  assert.equal(result.items.length, SKU_PAGE_SIZE)
  assert.equal(result.hasMore, false)
})

test('issue #33 回归：并发中途某页报错可保留已提交进度并续取补齐', async () => {
  let failOnce = true
  let lastProgress = null
  const fetchPage = async ({ page }) => {
    if (page === 3 && failOnce) {
      failOnce = false
      throw new Error('第 3 页暂时失败')
    }
    return {
      total: 2000,
      list: Array.from({ length: SKU_PAGE_SIZE }, (_, i) => ({ skuId: `p${page}-${i}`, materialId: 'm1' })),
    }
  }

  await assert.rejects(
    () => fetchAllMaterialSkus('m1', fetchPage, () => true, { onProgress: (p) => { lastProgress = p } }),
    /第 3 页暂时失败/,
  )
  assert.ok(lastProgress)
  assert.ok(lastProgress.loadedPages >= 1)

  const resumed = await fetchAllMaterialSkus('m1', fetchPage, () => true, { cursor: lastProgress })
  assert.ok(resumed)
  assert.equal(resumed.items.length, 2000)
  assert.equal(resumed.hasMore, false)
})

test('issue #33 回归：filterSkuOptions 按颜色、规格、编码及多词定位末项', () => {
  const options = makeSkus('m1', 525)
  assert.equal(filterSkuOptions(options, '').length, 525)
  const byCode = filterSkuOptions(options, 's00525')
  assert.deepEqual(byCode.map((o) => o.skuId), ['m1-sku-525'])
  const byWords = filterSkuOptions(options, '颜色25 规格21')
  assert.deepEqual(byWords.map((o) => o.skuId), ['m1-sku-525'])
  assert.equal(filterSkuOptions(options, '不存在').length, 0)
})

// ---------- PriceForm 组件级验证（渐进显示、再取、换物料/关弹窗作废、保存后调价显示） ----------

const bridgeKey = '__priceFormTestBridge__'
globalThis[bridgeKey] = {
  pick: async () => ({ list: [], total: 0 }),
  current: async () => ({ current: null, unit: 'METER', supplierTaxPct: 13 }),
  record: async () => {},
}

const PRICE_FORM_MOCKS = {
  'element-plus': `
    export const ElMessage = { info: () => {}, warning: () => {}, error: () => {}, success: () => {} }
  `,
  '@/api/basic': `
    export const materialApi = { pick: (params) => globalThis['${bridgeKey}'].pick(params) }
  `,
  '@/api/price': `
    export const priceApi = {
      current: (params, opts) => globalThis['${bridgeKey}'].current(params, opts),
      record: (data) => globalThis['${bridgeKey}'].record(data),
    }
  `,
  '@/components/DataPick.vue': `
    import { defineComponent } from 'vue'
    export default defineComponent({
      name: 'DataPick',
      props: ['modelValue', 'kind', 'single', 'params'],
      emits: ['update:modelValue', 'pick'],
      setup(props, { emit }) {
        if (props.kind === 'sku') globalThis['${bridgeKey}'].emitPickMaterial = (rows) => emit('pick', rows)
        return () => null
      },
    })
  `,
  '@/components/DictSelect.vue': `
    import { defineComponent } from 'vue'
    export default defineComponent({ name: 'DictSelect', props: ['modelValue', 'type', 'disabled'], setup: () => () => null })
  `,
  '@/components/SupplierSelect.vue': `
    import { defineComponent } from 'vue'
    export default defineComponent({ name: 'SupplierSelect', props: ['modelValue'], setup: () => () => null })
  `,
  '@/composables/useDict': `
    export const useDict = () => ({ labelOf: (v) => v === 'METER' ? '米' : (v || '') })
  `,
  '@/composables/useUnsavedChanges': `
    import { ref } from 'vue'
    export const useUnsavedChanges = () => ({ dirty: ref(false), markSaved: () => {}, beforeClose: (done) => done() })
  `,
  '@/stores/user': `
    export const useUserStore = () => ({ hasPerm: () => true })
  `,
  '@/utils/request': `
    export class ApiError extends Error {
      constructor(code, message) { super(message); this.code = code }
    }
  `,
}

function compileSfc(filePath) {
  const source = readFileSync(filePath, 'utf8')
  const { descriptor, errors } = parse(source, { filename: filePath })
  if (errors.length > 0) throw errors[0]
  const id = 'price-form-test'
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
    if (Object.hasOwn(PRICE_FORM_MOCKS, specifier)) {
      return { url: `pf-mock:///${encodeURIComponent(specifier)}`, format: 'module', shortCircuit: true }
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
      if (!existsSync(base) && existsSync(`${base}.ts`)) {
        return { url: pathToFileURL(`${base}.ts`).href, format: 'module-typescript', shortCircuit: true }
      }
    }
    const parentContext = context.parentURL?.startsWith('pf-mock:///')
      ? { ...context, parentURL: import.meta.url }
      : context
    return nextResolve(specifier, parentContext)
  },
  load(url, context, nextLoad) {
    if (url.startsWith('pf-mock:///')) {
      const key = decodeURIComponent(url.slice('pf-mock:///'.length))
      return { format: 'module', source: PRICE_FORM_MOCKS[key], shortCircuit: true }
    }
    if (url.startsWith('file://') && url.endsWith('.vue')) {
      return { format: 'module', source: compileSfc(fileURLToPath(url)), shortCircuit: true }
    }
    return nextLoad(url, context)
  },
})

const { default: PriceForm } = await import('../src/components/price/PriceForm.vue')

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
    const idx = anchor ? parent.children.indexOf(anchor) : -1
    if (idx >= 0) parent.children.splice(idx, 0, child)
    else parent.children.push(child)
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

function findNodes(node, pred, out = []) {
  if (!node) return out
  if (pred(node)) out.push(node)
  for (const c of node.children ?? []) findNodes(c, pred, out)
  return out
}

function mountPriceForm() {
  const ui = {
    visible: false,
    close: null,
    selectOptions: [],
    selectLoading: false,
    selectValue: null,
    setSelectValue: null,
    filterSku: null,
    setPrice: null,
    recorded: [],
    pickCalls: [],
  }
  const passThrough = (name, props = []) => defineComponent({
    name,
    props,
    setup: (_p, { slots, attrs }) => () => h('div', { ...attrs, 'data-comp': name }, [slots.default?.(), slots.footer?.()]),
  })

  const root = createNode('root')
  let exposed = null
  const Host = defineComponent({
    setup: () => () => h(PriceForm, { ref: (inst) => { exposed = inst } }),
  })
  const app = renderer.createApp(Host)
  app.component('ElDialog', defineComponent({
    name: 'ElDialog',
    props: { modelValue: Boolean, title: String },
    emits: ['update:modelValue'],
    setup(props, { slots, emit }) {
      ui.close = () => emit('update:modelValue', false)
      return () => {
        ui.visible = props.modelValue
        return h('div', { class: 'el-dialog' }, props.modelValue ? [slots.default?.(), slots.footer?.()] : [])
      }
    },
  }))
  app.component('ElForm', defineComponent({
    name: 'ElForm',
    setup(_p, { slots, expose }) {
      expose({ validate: async () => true, clearValidate: () => {} })
      return () => h('div', { class: 'el-form' }, slots.default?.())
    },
  }))
  app.component('ElFormItem', defineComponent({
    name: 'ElFormItem',
    props: { label: String },
    setup(props, { slots }) {
      return () => h('div', { class: 'el-form-item', 'data-label': props.label }, slots.default?.())
    },
  }))
  app.component('ElSelectV2', defineComponent({
    name: 'ElSelectV2',
    props: { modelValue: [String, null], options: Array, loading: Boolean, filterMethod: Function, noDataText: String },
    emits: ['update:modelValue', 'visible-change'],
    setup(props, { emit }) {
      ui.setSelectValue = (v) => emit('update:modelValue', v)
      return () => {
        ui.selectValue = props.modelValue
        ui.selectOptions = props.options ?? []
        ui.selectLoading = Boolean(props.loading)
        ui.filterSku = props.filterMethod
        return h('div', { class: 'el-select-v2' })
      }
    },
  }))
  app.component('ElButton', defineComponent({
    name: 'ElButton',
    emits: ['click'],
    setup(_p, { slots, emit, attrs }) {
      return () => h('button', { ...attrs, onClick: () => emit('click') }, slots.default?.())
    },
  }))
  app.component('ElInputNumber', defineComponent({
    name: 'ElInputNumber',
    props: { modelValue: Number },
    emits: ['update:modelValue'],
    setup(_p, { emit }) {
      if (!ui.setPrice) ui.setPrice = (v) => emit('update:modelValue', v)
      return () => h('div', { class: 'el-input-number' })
    },
  }))
  app.component('ElRadioGroup', passThrough('ElRadioGroup', ['modelValue']))
  app.component('ElRadioButton', passThrough('ElRadioButton', ['value']))
  app.component('ElDatePicker', passThrough('ElDatePicker', ['modelValue']))
  app.component('ElCheckbox', passThrough('ElCheckbox', ['modelValue']))
  app.component('ElInput', passThrough('ElInput', ['modelValue']))
  app.mount(root)

  const skuField = () => findNodes(root, (n) => n.props['data-label'] === '颜色 / SKU')[0]
  const skuStatusNode = () => findNodes(skuField(), (n) => String(n.props.class ?? '').includes('sku-status'))[0]
  const skuStatusText = () => {
    const node = skuStatusNode()
    return node ? collectText(node).trim() : ''
  }
  const skuStatusClass = () => {
    const cls = skuStatusNode()?.props.class
    return Array.isArray(cls) ? cls.join(' ') : String(cls ?? '')
  }
  const clickButton = async (label) => {
    const btn = findNodes(root, (n) => n.tag === 'button' && collectText(n).trim() === label)[0]
    assert.ok(btn, `应找到按钮「${label}」`)
    btn.props.onClick()
    await flush()
  }

  return { ui, open: (...args) => exposed.open(...args), skuField, skuStatusText, skuStatusClass, clickButton, unmount: () => app.unmount() }
}

test('issue #33 验收：PriceForm 渐进展示进度与已取选项、50,001 提示并可「再取」，保存后调价显示所选 SKU（没颜色规格的只显示编码）', async () => {
  const vm = mountPriceForm()
  const pending = []
  globalThis[bridgeKey].pick = (params) => {
    vm.ui.pickCalls.push({ ...params, signal: currentReadScope()?.signal })
    if (params.materialId === 'm-slow') {
      const d = deferred()
      pending.push({ page: params.page, d })
      return d.promise
    }
    const total = 50_001
    const start = (params.page - 1) * params.size
    const len = Math.max(0, Math.min(params.size, total - start))
    return Promise.resolve({
      total,
      list: Array.from({ length: len }, (_, i) => ({
        skuId: `sku-${start + i + 1}`,
        skuCode: `M1-S${String(start + i + 1).padStart(5, '0')}`,
        materialId: 'm1',
        materialCode: 'M1',
        materialName: '棉布',
        colorName: `色${start + i + 1}`,
        spec: '150cm',
        purchaseUnit: 'METER',
      })),
    })
  }
  globalThis[bridgeKey].record = async (data) => { vm.ui.recorded.push(data) }

  // 1. 渐进加载：第 1 页返回后下拉立即可见 500 条（不因 loading=true 隐藏选项），下方显示进度
  vm.open({ kind: 'material', id: 'm-slow', code: 'MS', name: '慢物料' })
  await flush()
  assert.equal(vm.ui.selectLoading, true)
  assert.equal(pending.length, 1)

  pending.shift().d.resolve({
    total: 20_000,
    list: Array.from({ length: 500 }, (_, i) => ({
      skuId: `ms-${i + 1}`,
      skuCode: `MS-${i + 1}`,
      materialId: 'm-slow',
      materialCode: 'MS',
      materialName: '慢物料',
      colorName: `色${i + 1}`,
      spec: '',
      purchaseUnit: 'METER',
    })),
  })
  await flush()
  assert.equal(vm.ui.selectOptions.length, 500)
  assert.equal(vm.ui.selectLoading, false)
  assert.equal(vm.skuStatusText(), '正在取 SKU：已取 500 / 20,000')
  assert.equal(pending.length, 4)

  // 关闭对话框：中止在途请求，晚到响应被忽略
  const slowSignals = vm.ui.pickCalls.map((c) => c.signal)
  vm.ui.close()
  await flush()
  assert.ok(slowSignals.every((s) => s.aborted))
  pending.shift().d.resolve({
    total: 20_000,
    list: Array.from({ length: 500 }, (_, i) => ({
      skuId: `ms-late-${i}`,
      skuCode: `MS-L-${i}`,
      materialId: 'm-slow',
      materialCode: 'MS',
      materialName: '慢物料',
      colorName: '晚',
      spec: '',
      purchaseUnit: 'METER',
    })),
  })
  await flush()
  assert.equal(vm.ui.selectOptions.length, 500)

  // 2. 50,001 个 SKU：第一轮停在 50,000，显示明确提示与「再取」按钮
  vm.ui.pickCalls.length = 0
  vm.open({ kind: 'supplier', id: 'sup-1', code: 'S1', name: '甲供应商' })
  await flush()
  globalThis[bridgeKey].emitPickMaterial([{ materialId: 'm1', materialCode: 'M1', materialName: '棉布' }])
  await new Promise((r) => Promise.resolve().then(() => r()))
  for (let i = 0; i < 60 && vm.ui.selectOptions.length < 50_000; i++) {
    await flush()
  }
  await flush()
  assert.equal(vm.ui.selectOptions.length, 50_000)
  assert.ok(vm.skuStatusText().includes('这个物料有 50,001 个启用的 SKU，下拉里先列了 50,000 个'))

  // 点「再取」补齐到 50,001，搜并选中末项保存
  await vm.clickButton('再取')
  await flush()
  assert.equal(vm.ui.selectOptions.length, 50_001)
  assert.equal(vm.skuStatusText(), '')

  vm.ui.filterSku('M1-S50001')
  await flush()
  assert.deepEqual(vm.ui.selectOptions.map((o) => o.value), ['sku-50001'])
  vm.ui.setSelectValue('sku-50001')
  vm.ui.setPrice(25.5)
  await flush()
  await vm.clickButton('记下这条价格')
  assert.equal(vm.ui.recorded.length, 1)
  assert.equal(vm.ui.recorded[0].materialSkuId, 'sku-50001')

  // 3. 换物料：旧请求被中止且晚到响应不污染新物料
  vm.ui.pickCalls.length = 0
  pending.length = 0
  vm.open({ kind: 'supplier', id: 'sup-1', code: 'S1', name: '甲供应商' })
  await flush()
  globalThis[bridgeKey].emitPickMaterial([{ materialId: 'm-slow', materialCode: 'MS', materialName: '慢物料' }])
  await flush()
  const staleReq = pending.shift()
  const staleSignal = vm.ui.pickCalls[0].signal
  globalThis[bridgeKey].emitPickMaterial([{ materialId: 'm1', materialCode: 'M1', materialName: '棉布' }])
  assert.equal(staleSignal.aborted, true)
  staleReq.d.resolve({
    total: 1,
    list: [{ skuId: 'stale-1', skuCode: 'STALE', materialId: 'm-slow', materialCode: 'MS', materialName: '慢物料', colorName: '旧', spec: '', purchaseUnit: 'METER' }],
  })
  for (let i = 0; i < 60 && vm.ui.selectOptions.length < 50_000; i++) {
    await flush()
  }
  await flush()
  assert.equal(vm.ui.selectOptions[0].value, 'sku-1')

  // 4. 调价打开：不调用 materialApi.pick，直接展示该行 SKU 名称与编码
  vm.ui.pickCalls.length = 0
  const adjustRow = {
    id: 'price-1',
    type: 'MATERIAL',
    supplierId: 'sup-1',
    supplierName: '甲供应商',
    materialId: 'm1',
    materialCode: 'M1',
    materialName: '棉布',
    materialSkuId: 'sku-50001',
    skuCode: 'M1-S50001',
    skuColorName: '色50001',
    skuSpec: '150cm',
    styleId: null,
    styleCode: null,
    styleName: null,
    processMode: null,
    price: 25.5,
    unit: 'METER',
    taxPct: 13,
    taxIncluded: true,
    freightIncluded: true,
  }
  vm.open({ kind: 'material', id: 'm1', code: 'M1', name: '棉布' }, adjustRow)
  await flush()
  assert.equal(vm.ui.pickCalls.length, 0)
  assert.equal(collectText(vm.skuField()).trim(), '色50001 · 150cm（M1-S50001）')

  // 没有颜色、规格的 SKU 只显示编码，不写成「编码（编码）」
  vm.ui.close()
  await flush()
  vm.open(
    { kind: 'material', id: 'm1', code: 'M1', name: '棉布' },
    { ...adjustRow, id: 'price-2', materialSkuId: 'sku-plain', skuCode: 'M1-PLAIN', skuColorName: null, skuSpec: null },
  )
  await flush()
  assert.equal(collectText(vm.skuField()).trim(), 'M1-PLAIN')

  vm.unmount()
})

test('issue #33 验收：PriceForm 取完但少于 total 时红字提示「只取到 500 个」，点「重新取」从第 1 页重来，正常取全无提示', async () => {
  const vm = mountPriceForm()
  let ignorePage = true
  const fixedPage = Array.from({ length: 500 }, (_, i) => ({
    skuId: `dup-${i + 1}`,
    skuCode: `MD-S${String(i + 1).padStart(5, '0')}`,
    materialId: 'm-dup',
    materialCode: 'MD',
    materialName: '重复页物料',
    colorName: `色${i + 1}`,
    spec: '150cm',
    purchaseUnit: 'METER',
  }))

  globalThis[bridgeKey].pick = async (params) => {
    vm.ui.pickCalls.push({ ...params })
    const total = 20_000
    if (ignorePage) return { total, list: fixedPage }
    const start = (params.page - 1) * params.size
    const len = Math.max(0, Math.min(params.size, total - start))
    return {
      total,
      list: Array.from({ length: len }, (_, i) => ({
        skuId: `full-${start + i + 1}`,
        skuCode: `MD-S${String(start + i + 1).padStart(5, '0')}`,
        materialId: 'm-dup',
        materialCode: 'MD',
        materialName: '重复页物料',
        colorName: `色${start + i + 1}`,
        spec: '150cm',
        purchaseUnit: 'METER',
      })),
    }
  }

  // 1. 服务器不认 page，total 为 20,000，停在 500 条并红字提示「只取到 500 个」
  vm.open({ kind: 'material', id: 'm-dup', code: 'MD', name: '重复页物料' })
  for (let i = 0; i < 20; i++) await flush()
  assert.equal(vm.ui.selectOptions.length, 500)
  assert.ok(vm.skuStatusClass().includes('danger'), `期望红字样式 danger，实际 ${vm.skuStatusClass()}`)
  assert.ok(vm.skuStatusText().includes('这个物料有 20,000 个启用的 SKU，只取到 500 个'))

  // 2. 恢复正常分页后点「重新取」：从第 1 页重来，全部取全后提示消失
  vm.ui.pickCalls.length = 0
  ignorePage = false
  await vm.clickButton('重新取')
  assert.equal(vm.ui.pickCalls[0].page, 1)
  for (let i = 0; i < 60 && vm.ui.selectOptions.length < 20_000; i++) {
    await flush()
  }
  await flush()
  assert.equal(vm.ui.pickCalls.length, 40)
  assert.equal(vm.ui.selectOptions.length, 20_000)
  assert.equal(vm.skuStatusText(), '')

  vm.unmount()
})
