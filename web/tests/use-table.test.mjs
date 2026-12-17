import assert from 'node:assert/strict'
import { existsSync } from 'node:fs'
import { registerHooks } from 'node:module'
import { dirname, resolve } from 'node:path'
import test from 'node:test'
import { fileURLToPath, pathToFileURL } from 'node:url'
import axios from 'axios'
import { createRenderer, defineComponent, nextTick } from 'vue'
import { currentReadScope } from '../src/utils/requestScope.ts'

const bridgeKey = '__useTableUnitTestBridge__'
const infoMessages = []
const downloadCalls = []
globalThis[bridgeKey] = {
  info: (msg) => infoMessages.push(msg),
  download: async (...args) => { downloadCalls.push(args) },
}

const MOCKS = {
  'element-plus': `
    const bridge = globalThis['${bridgeKey}']
    export const ElMessage = {
      info: (msg) => bridge.info(msg),
      warning: () => {},
      error: () => {},
    }
  `,
  '@/utils/request': `
    const bridge = globalThis['${bridgeKey}']
    export class ApiError extends Error {
      constructor(code, message) {
        super(message)
        this.code = code
      }
    }
    export const download = (...args) => bridge.download(...args)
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

async function flush() {
  for (let i = 0; i < 4; i++) {
    await Promise.resolve()
    await nextTick()
  }
}

function mountTable(extra = {}) {
  infoMessages.length = 0
  downloadCalls.length = 0
  const requests = []
  let table
  const Comp = defineComponent({
    setup() {
      table = useTable({
        fetch: (params) => {
          const d = deferred()
          requests.push({ params: { ...params }, signal: currentReadScope()?.signal, ...d })
          return d.promise
        },
        query: { keyword: '' },
        exportUrl: '/api/items/export',
        exportName: 'items.xlsx',
        ...extra,
      })
      return () => null
    },
  })
  const app = renderer.createApp(Comp)
  app.mount({ tag: 'root' })
  return { table, requests, unmount: () => app.unmount() }
}

test('useTable：第 3 页失败时清空 list、total 与导出快照，保留 page 为 3 并提示先成功查询', async () => {
  const { table, requests, unmount } = mountTable()
  requests[0].resolve({ list: [{ id: '1' }], total: 60 })
  await flush()

  table.page.value = 3
  await flush()
  assert.equal(requests.length, 2)
  assert.equal(requests[1].params.page, 3)
  requests[1].resolve({ list: [{ id: '3' }], total: 60 })
  await flush()
  assert.deepEqual(table.list.value, [{ id: '3' }])
  assert.equal(table.total.value, 60)

  const reloading = table.load()
  assert.equal(requests.length, 3)
  requests[2].reject(new ApiError(500, '服务异常'))
  await reloading
  await flush()

  assert.deepEqual(table.list.value, [])
  assert.equal(table.total.value, 0)
  assert.equal(table.error.value, '服务异常')
  assert.equal(table.page.value, 3)
  assert.equal(table.size.value, 20)
  assert.equal(table.loading.value, false)
  assert.equal(requests.length, 3)

  await table.exportFile()
  assert.equal(downloadCalls.length, 0)
  assert.equal(infoMessages.length, 1)
  assert.ok(String(infoMessages[0]).includes('请先成功查询'))

  // 空消息错误也必须给出非空文案，避免 error 为 falsy 导致分页露出
  const emptyErr = table.load()
  requests[3].reject(new ApiError(500, ''))
  await emptyErr
  assert.equal(table.error.value, '查询失败，请重试')

  unmount()
})

test('useTable：失败后重试期间保持 error，成功后恢复数据并清除 error', async () => {
  const { table, requests, unmount } = mountTable()
  requests[0].reject(new ApiError(500, '超时'))
  await flush()
  assert.equal(table.error.value, '超时')

  const retry = table.load()
  assert.equal(table.loading.value, true)
  // 开始重新取时不清 error，避免分页以 total=0 露出把页码拉回 1
  assert.equal(table.error.value, '超时')

  requests[1].resolve({ list: [{ id: 'ok' }], total: 1 })
  await retry
  await flush()

  assert.deepEqual(table.list.value, [{ id: 'ok' }])
  assert.equal(table.total.value, 1)
  assert.equal(table.error.value, null)
  assert.equal(table.loading.value, false)

  unmount()
})

test('useTable：先发请求晚回来且失败时，不清掉后发成功的结果', async () => {
  const { table, requests, unmount } = mountTable()
  requests[0].resolve({ list: [{ id: 'init' }], total: 1 })
  await flush()

  table.query.keyword = 'a'
  table.search()
  table.query.keyword = 'b'
  table.search()
  assert.equal(requests.length, 3)

  requests[2].resolve({ list: [{ id: 'b1' }], total: 1 })
  await flush()
  assert.deepEqual(table.list.value, [{ id: 'b1' }])
  assert.equal(table.total.value, 1)
  assert.equal(table.error.value, null)

  requests[1].reject(new ApiError(500, '旧请求失败'))
  await flush()

  assert.deepEqual(table.list.value, [{ id: 'b1' }])
  assert.equal(table.total.value, 1)
  assert.equal(table.error.value, null)
  assert.equal(table.loading.value, false)

  await table.exportFile()
  assert.equal(downloadCalls.length, 1)
  assert.deepEqual(downloadCalls[0][1], { keyword: 'b' })

  unmount()
})

test('useTable：取消不算失败，不清空已有数据也不设 error', async () => {
  const { table, requests, unmount } = mountTable()
  requests[0].resolve({ list: [{ id: '1' }], total: 1 })
  await flush()

  // 1. axios 取消错误
  const p1 = table.load()
  requests[1].reject(new axios.CanceledError('canceled'))
  await p1
  await flush()
  assert.deepEqual(table.list.value, [{ id: '1' }])
  assert.equal(table.total.value, 1)
  assert.equal(table.error.value, null)
  assert.equal(table.loading.value, false)

  // 2. 主动 cancel() 后在途请求报错
  const p2 = table.load()
  table.cancel()
  assert.equal(requests[2].signal.aborted, true)
  requests[2].reject(new ApiError(500, '晚到的报错'))
  await p2
  await flush()
  assert.deepEqual(table.list.value, [{ id: '1' }])
  assert.equal(table.total.value, 1)
  assert.equal(table.error.value, null)
  assert.equal(table.loading.value, false)

  unmount()
})

test('useTable：成功后页码超出总页数时退到最后一页，且只多取一次', async () => {
  const { table, requests, unmount } = mountTable()
  requests[0].resolve({ list: [{ id: '1' }], total: 60 })
  await flush()

  table.page.value = 3
  await flush()
  requests[1].reject(new ApiError(500, '暂不可用'))
  await flush()
  assert.equal(table.page.value, 3)
  assert.equal(table.error.value, '暂不可用')

  // 重试第 3 页成功，但总数只剩 35（2 页）
  const retry = table.load()
  requests[2].resolve({ list: [], total: 35 })
  await retry
  await flush()

  assert.equal(table.page.value, 2)
  assert.equal(requests.length, 4)
  assert.equal(requests[3].params.page, 2)
  assert.equal(requests[3].params.size, 20)

  requests[3].resolve({ list: [{ id: 'p2-last' }], total: 35 })
  await flush()
  assert.equal(requests.length, 4)
  assert.deepEqual(table.list.value, [{ id: 'p2-last' }])
  assert.equal(table.total.value, 35)
  assert.equal(table.page.value, 2)
  assert.equal(table.error.value, null)

  // 数据被删空（total=0）时退回第 1 页，只多取一次
  const refresh = table.load()
  requests[4].resolve({ list: [], total: 0 })
  await refresh
  await flush()
  assert.equal(table.page.value, 1)
  assert.equal(requests.length, 6)
  assert.equal(requests[5].params.page, 1)

  requests[5].resolve({ list: [], total: 0 })
  await flush()
  assert.equal(requests.length, 6)
  assert.equal(table.page.value, 1)

  unmount()
})
