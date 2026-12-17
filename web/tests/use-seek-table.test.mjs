import assert from 'node:assert/strict'
import { existsSync } from 'node:fs'
import { registerHooks } from 'node:module'
import { dirname, resolve } from 'node:path'
import test from 'node:test'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { createRenderer, defineComponent, nextTick } from 'vue'
import { currentReadScope } from '../src/utils/requestScope.ts'

const bridgeKey = '__useSeekTableUnitTestBridge__'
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

const { useSeekTable } = await import('../src/composables/useSeekTable.ts')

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

function mountSeekTable(extra = {}) {
  infoMessages.length = 0
  downloadCalls.length = 0
  const requests = []
  let table
  const Comp = defineComponent({
    setup() {
      table = useSeekTable({
        fetch: (params) => {
          const d = deferred()
          requests.push({ params: { ...params }, signal: currentReadScope()?.signal, ...d })
          return d.promise
        },
        query: { keyword: '' },
        ...extra,
      })
      return () => null
    },
  })
  const app = renderer.createApp(Comp)
  app.mount({ tag: 'root' })
  return { table, requests, unmount: () => app.unmount() }
}

test('useSeekTable：第 3 页失败时清空 list、hasMore 与 nextCursor，保留 page=3 且重试沿用同一 cursor，成功后清除 error', async () => {
  const { table, requests, unmount } = mountSeekTable()
  assert.equal(requests.length, 1)
  assert.equal(requests[0].params.cursor, undefined)
  requests[0].resolve({ list: [{ id: '1' }], nextCursor: 'c2', hasMore: true })
  await flush()

  table.next()
  assert.equal(table.page.value, 2)
  assert.equal(requests[1].params.cursor, 'c2')
  requests[1].resolve({ list: [{ id: '2' }], nextCursor: 'c3', hasMore: true })
  await flush()

  table.next()
  assert.equal(table.page.value, 3)
  assert.equal(requests[2].params.cursor, 'c3')
  requests[2].resolve({ list: [{ id: '3' }], nextCursor: 'c4', hasMore: true })
  await flush()

  // 第 3 页刷新失败
  const failing = table.load()
  assert.equal(requests[3].params.cursor, 'c3')
  requests[3].reject(new Error('服务异常'))
  await failing
  await flush()

  assert.deepEqual(table.list.value, [])
  assert.equal(table.hasMore.value, false)
  assert.equal(table.page.value, 3)
  assert.equal(table.error.value, '服务异常')
  assert.equal(table.loading.value, false)

  // 失败后「下一页」不可推进
  table.next()
  assert.equal(requests.length, 4)
  assert.equal(table.page.value, 3)

  // 重试：期间保持 error，且 cursor 仍是第 3 页原来的 c3
  const retry = table.load()
  assert.equal(requests.length, 5)
  assert.equal(requests[4].params.cursor, 'c3')
  assert.equal(table.error.value, '服务异常')

  requests[4].resolve({ list: [{ id: '3b' }], nextCursor: 'c4b', hasMore: true })
  await retry
  await flush()

  assert.deepEqual(table.list.value, [{ id: '3b' }])
  assert.equal(table.hasMore.value, true)
  assert.equal(table.page.value, 3)
  assert.equal(table.error.value, null)

  // 下一页使用重试返回的新游标 c4b
  table.next()
  assert.equal(requests[5].params.cursor, 'c4b')
  requests[5].resolve({ list: [{ id: '4' }], nextCursor: null, hasMore: false })
  await flush()

  // 空消息错误也给出非空兜底文案
  const emptyErr = table.load()
  requests[6].reject(new Error(''))
  await emptyErr
  assert.equal(table.error.value, '查询失败，请重试')

  unmount()
})

test('useSeekTable：旧请求晚回来失败时，不清掉新结果', async () => {
  const { table, requests, unmount } = mountSeekTable()
  requests[0].resolve({ list: [{ id: 'init' }], nextCursor: 'c1', hasMore: true })
  await flush()

  table.query.keyword = 'a'
  table.search()
  table.query.keyword = 'b'
  table.search()
  assert.equal(requests.length, 3)
  assert.equal(requests[1].signal.aborted, true)

  requests[2].resolve({ list: [{ id: 'b1' }], nextCursor: 'cb2', hasMore: true })
  await flush()
  assert.deepEqual(table.list.value, [{ id: 'b1' }])
  assert.equal(table.hasMore.value, true)
  assert.equal(table.error.value, null)

  requests[1].reject(new Error('旧请求失败'))
  await flush()
  assert.deepEqual(table.list.value, [{ id: 'b1' }])
  assert.equal(table.hasMore.value, true)
  assert.equal(table.error.value, null)
  assert.equal(table.loading.value, false)

  unmount()
})

test('useSeekTable：失败后导出提示请先成功查询，不触发导出', async () => {
  let exporterCalls = 0
  const { table, requests, unmount } = mountSeekTable({
    exporter: () => { exporterCalls += 1 },
  })
  requests[0].resolve({ list: [{ id: '1' }], nextCursor: null, hasMore: false })
  await flush()

  const failing = table.load()
  requests[1].reject(new Error('查询超时'))
  await failing
  await flush()

  await table.exportFile()
  assert.equal(exporterCalls, 0)
  assert.equal(downloadCalls.length, 0)
  assert.equal(infoMessages.length, 1)
  assert.ok(String(infoMessages[0]).includes('请先成功查询'))

  unmount()
})
