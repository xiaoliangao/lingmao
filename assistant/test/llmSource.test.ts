import assert from 'node:assert/strict'
import { describe, test } from 'node:test'
import type { LlmConfig } from '../src/config.ts'
import type { LlmProvider } from '../src/llm.ts'
import { LlmSource } from '../src/llmSource.ts'

/** 模型从管理后台取（RFC 022 §7）：app 的 /internal/assistant/llm，取不到用上次的、没有用 .env 的 */

const ENV: LlmConfig = { baseUrl: 'https://env.example/v1', apiKey: 'sk-env', model: 'env-model', mode: 'external', streamUsage: true, timeoutMs: 90_000 }
const fakeProvider: LlmProvider = { chat: async () => ({ content: '', toolCalls: [], usage: null }) }

function setup(replies: Array<() => Response>, opts: { internalKey?: string; envConfig?: LlmConfig | null } = {}) {
  let clock = 1_000_000
  const calls: Array<{ url: string; key: string | null }> = []
  const made: LlmConfig[] = []
  const logs: string[] = []
  const fetchImpl = (async (url: string | URL | Request, init?: RequestInit) => {
    calls.push({ url: String(url), key: new Headers(init?.headers).get('X-Internal-Key') })
    const next = replies.shift()
    if (!next) throw new Error('没有准备回复')
    return next()
  }) as typeof fetch
  const source = new LlmSource({
    appBaseUrl: 'http://app:8080/',
    internalKey: opts.internalKey ?? 'k-123',
    envConfig: opts.envConfig === undefined ? ENV : opts.envConfig,
    streamUsage: false,
    timeoutMs: 30_000,
    fetchImpl,
    makeProvider: (c) => {
      made.push(c)
      return fakeProvider
    },
    log: (_level, msg) => logs.push(msg),
    now: () => clock,
  })
  return { source, calls, made, logs, tick: (ms: number) => (clock += ms) }
}

const ok = (data: unknown) => () => new Response(JSON.stringify({ code: 0, msg: 'ok', data }), { status: 200 })
const ADMIN = { baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1/', apiKey: 'sk-admin', model: 'qwen-plus', mode: 'external' }

describe('LlmSource', () => {
  test('管理后台配了就用它（带上 .env 的超时、stream_options 设置），5 秒内不重复取，Key 没变不重建', async () => {
    const t = setup([ok(ADMIN), ok({ ...ADMIN, model: 'qwen-max' })])
    const a = await t.source.resolve()
    assert.equal(a?.config.model, 'qwen-plus')
    assert.equal(a?.config.apiKey, 'sk-admin')
    assert.equal(a?.config.baseUrl, 'https://dashscope.aliyuncs.com/compatible-mode/v1')
    assert.equal(a?.config.streamUsage, false)
    assert.equal(a?.config.timeoutMs, 30_000)
    assert.deepEqual(t.calls, [{ url: 'http://app:8080/internal/assistant/llm', key: 'k-123' }])
    t.tick(4_999)
    await t.source.resolve()
    assert.equal(t.calls.length, 1)
    assert.equal(t.made.length, 1)

    t.tick(2)
    assert.equal((await t.source.resolve())?.config.model, 'qwen-max')
    assert.equal(t.made.length, 2)
  })

  test('管理后台没配助手的模型（data 是 null）用 .env 的；.env 也没有就是 null', async () => {
    assert.equal((await setup([ok(null)]).source.resolve())?.config.model, 'env-model')
    assert.equal(await setup([ok(null)], { envConfig: null }).source.resolve(), null)
  })

  test('取不到（app 在重启、Key 不对）：用上次取到的，没取到过用 .env 的；2 秒后再试；日志只记开头一次', async () => {
    const t = setup([ok(ADMIN), () => { throw new Error('connect ECONNREFUSED') }, () => new Response('{"code":403}', { status: 403 }), ok(null)])
    await t.source.resolve()
    t.tick(10_001)
    assert.equal((await t.source.resolve())?.config.model, 'qwen-plus')
    t.tick(1_000)
    await t.source.resolve()
    assert.equal(t.calls.length, 2)
    t.tick(1_001)
    assert.equal((await t.source.resolve())?.config.model, 'qwen-plus')
    assert.deepEqual(t.logs, ['llm config fetch failed'])
    t.tick(2_001)
    assert.equal((await t.source.resolve())?.config.model, 'env-model')
    assert.deepEqual(t.logs, ['llm config fetch failed', 'llm config fetched again'])

    const fresh = setup([() => { throw new Error('timeout') }])
    assert.equal((await fresh.source.resolve())?.config.model, 'env-model')
  })

  test('没有 ASSISTANT_INTERNAL_KEY（开发环境）：不去 app 取，只用 .env 的', async () => {
    const t = setup([], { internalKey: ' ' })
    assert.equal((await t.source.resolve())?.config.model, 'env-model')
    assert.equal(t.calls.length, 0)
  })

  test('同时来几个问话只取一次；app 回的不像样（没有模型名、地址不是 http）当没配', async () => {
    const t = setup([ok(ADMIN)])
    await Promise.all([t.source.resolve(), t.source.resolve(), t.source.resolve()])
    assert.equal(t.calls.length, 1)
    assert.equal((await setup([ok({ ...ADMIN, model: ' ' })]).source.resolve())?.config.model, 'env-model')
    assert.equal((await setup([ok({ ...ADMIN, baseUrl: 'ftp://x' })]).source.resolve())?.config.model, 'env-model')
  })
})
