import assert from 'node:assert/strict'
import { existsSync } from 'node:fs'
import { registerHooks } from 'node:module'
import { dirname, resolve } from 'node:path'
import test from 'node:test'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { createRenderer, defineComponent, nextTick } from 'vue'
import { currentReadScope } from '../src/utils/requestScope.ts'

const MOCKS = {
  'element-plus': `
    export const ElMessage = { info: () => {}, warning: () => {}, error: () => {} }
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

const srcDir = fileURLToPath(new URL('../src', import.meta.url))
registerHooks({
  resolve(specifier, context, nextResolve) {
    if (Object.hasOwn(MOCKS, specifier)) {
      return { url: `test-mock:///${encodeURIComponent(specifier)}`, format: 'module', shortCircuit: true }
    }
    if (specifier.startsWith('@/')) {
      const base = resolve(srcDir, specifier.slice(2))
      const file = existsSync(base) ? base : `${base}.ts`
      if (existsSync(file)) return { url: pathToFileURL(file).href, format: 'module-typescript', shortCircuit: true }
    }
    if (specifier.startsWith('.') && context.parentURL?.startsWith('file://')) {
      const base = resolve(dirname(fileURLToPath(context.parentURL)), specifier)
      if (!existsSync(base) && existsSync(`${base}.ts`)) {
        return { url: pathToFileURL(`${base}.ts`).href, format: 'module-typescript', shortCircuit: true }
      }
    }
    return nextResolve(specifier, context)
  },
  load(url, context, nextLoad) {
    if (url.startsWith('test-mock:///')) {
      const key = decodeURIComponent(url.slice('test-mock:///'.length))
      return { format: 'module', source: MOCKS[key], shortCircuit: true }
    }
    return nextLoad(url, context)
  },
})

const { useTable } = await import('../src/composables/useTable.ts')
const { ApiError } = await import('@/utils/request')

const renderer = createRenderer({
  patchProp() {},
  insert() {},
  remove() {},
  createElement: (tag) => ({ tag }),
  createText: (text) => ({ text }),
  createComment: (text) => ({ text }),
  setText() {},
  setElementText() {},
  parentNode: () => null,
  nextSibling: () => null,
})

function deferred() {
  let resolveFn
  let rejectFn
  const promise = new Promise((res, rej) => {
    resolveFn = res
    rejectFn = rej
  })
  return { promise, resolve: resolveFn, reject: rejectFn }
}

function mountStatsTable(fetch) {
  let api
  const Comp = defineComponent({
    setup() {
      const table = useTable({
        fetch,
        query: { kind: '', dateFrom: undefined, dateTo: undefined },
        normalize: ({ kind, ...rest }) => ({ ...rest, kind: kind || undefined }),
      })
      const onFilterSearch = () => {
        if (table.page.value !== 1) {
          table.cancel()
          table.loading.value = true
        }
        table.search()
      }
      api = { ...table, onFilterSearch }
      return () => null
    },
  })
  const app = renderer.createApp(Comp)
  app.mount({ tag: 'root' })
  return { ...api, unmount: () => app.unmount() }
}

async function flush() {
  await Promise.resolve()
  await nextTick()
  await Promise.resolve()
}

test('供应商统计：逆序返回时旧请求不能覆盖新结果，且不清除新请求 loading', async () => {
  const requests = []
  const stats = mountStatsTable((params) => {
    const d = deferred()
    requests.push({ params, signal: currentReadScope()?.signal, ...d })
    return d.promise
  })

  // 初始查询（全部）
  requests[0].resolve({ list: [{ partnerId: 'init' }], total: 1 })
  await flush()

  // 先切 FINAL，再快速切 INCOMING
  stats.query.kind = 'FINAL'
  stats.onFilterSearch()
  stats.query.kind = 'INCOMING'
  stats.onFilterSearch()
  assert.equal(requests.length, 3)
  assert.equal(requests[1].signal.aborted, true)
  assert.equal(requests[2].signal.aborted, false)
  assert.equal(stats.loading.value, true)

  // INCOMING 先返回
  requests[2].resolve({ list: [{ partnerId: 'in-1' }], total: 1 })
  await flush()
  assert.deepEqual(stats.list.value, [{ partnerId: 'in-1' }])
  assert.equal(stats.loading.value, false)

  // FINAL 后返回（即使忽略 AbortSignal）
  requests[1].resolve({ list: [{ partnerId: 'final-1' }], total: 99 })
  await flush()
  assert.deepEqual(stats.list.value, [{ partnerId: 'in-1' }])
  assert.equal(stats.total.value, 1)
  assert.equal(stats.loading.value, false)

  stats.unmount()
})

test('供应商统计：正序返回时旧请求不覆盖数据也不关闭新请求 loading', async () => {
  const requests = []
  const stats = mountStatsTable((params) => {
    const d = deferred()
    requests.push({ params, ...d })
    return d.promise
  })
  requests[0].resolve({ list: [{ partnerId: 'init' }], total: 1 })
  await flush()

  stats.query.kind = 'FINAL'
  stats.onFilterSearch()
  stats.query.kind = 'INCOMING'
  stats.onFilterSearch()

  // 旧请求先成功返回
  requests[1].resolve({ list: [{ partnerId: 'final-stale' }], total: 10 })
  await flush()
  assert.deepEqual(stats.list.value, [{ partnerId: 'init' }])
  assert.equal(stats.loading.value, true)

  // 新请求后成功返回
  requests[2].resolve({ list: [{ partnerId: 'in-fresh' }], total: 2 })
  await flush()
  assert.deepEqual(stats.list.value, [{ partnerId: 'in-fresh' }])
  assert.equal(stats.total.value, 2)
  assert.equal(stats.loading.value, false)

  stats.unmount()
})

test('供应商统计：旧请求报错时，不关闭新请求 loading，也不污染当前结果与错误', async () => {
  const requests = []
  const stats = mountStatsTable((params) => {
    const d = deferred()
    requests.push({ params, ...d })
    return d.promise
  })
  requests[0].resolve({ list: [{ partnerId: 'init' }], total: 1 })
  await flush()

  // 正序返回：旧请求先回，新请求仍在加载
  stats.query.kind = 'FINAL'
  stats.onFilterSearch()
  stats.query.kind = 'INCOMING'
  stats.onFilterSearch()

  requests[1].reject(new ApiError(500, '旧请求失败'))
  await flush()
  assert.equal(stats.loading.value, true)
  assert.equal(stats.error.value, null)

  // 最新请求返回空结果
  requests[2].resolve({ list: [], total: 0 })
  await flush()
  assert.deepEqual(stats.list.value, [])
  assert.equal(stats.total.value, 0)
  assert.equal(stats.loading.value, false)
  assert.equal(stats.error.value, null)

  stats.unmount()
})

test('供应商统计：翻到第 26 页查第 501 家；切换日期或类型时作废旧请求并回到第 1 页', async () => {
  const requests = []
  const stats = mountStatsTable((params) => {
    const d = deferred()
    requests.push({ params, signal: currentReadScope()?.signal, ...d })
    return d.promise
  })
  requests[0].resolve({ list: [{ partnerId: 'p1' }], total: 501 })
  await flush()
  assert.equal(stats.total.value, 501)

  stats.page.value = 26
  await flush()
  assert.equal(requests[1].params.page, 26)
  assert.equal(requests[1].params.size, 20)

  // 第 26 页尚未返回时换日期
  stats.query.dateFrom = '2026-12-01'
  stats.query.dateTo = '2026-12-17'
  stats.onFilterSearch()
  assert.equal(stats.page.value, 1)
  assert.equal(requests[1].signal.aborted, true)
  assert.equal(stats.loading.value, true)

  // 第 26 页在 watch 触发新请求前立刻返回也不得写入
  requests[1].resolve({ list: [{ partnerId: 'stale-501' }], total: 501 })
  await flush()
  assert.equal(requests.length, 3)
  assert.equal(requests[2].params.page, 1)
  assert.equal(requests[2].params.dateFrom, '2026-12-01')
  assert.deepEqual(stats.list.value, [{ partnerId: 'p1' }])

  requests[2].resolve({ list: [{ partnerId: 'fresh-1' }], total: 1 })
  await flush()
  assert.deepEqual(stats.list.value, [{ partnerId: 'fresh-1' }])
  assert.equal(stats.total.value, 1)
  assert.equal(stats.loading.value, false)

  stats.unmount()
})
