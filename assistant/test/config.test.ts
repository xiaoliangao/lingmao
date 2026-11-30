import assert from 'node:assert/strict'
import { test } from 'node:test'
import { loadConfig } from '../src/config.ts'

const DB = { ASSISTANT_DATABASE_URL: 'postgres://scm_assistant@db/scm' }

test('模型没配：llm 是 null，服务照样能起；默认限额、只听本机', () => {
  const c = loadConfig({ ...DB })
  assert.equal(c.llm, null)
  assert.equal(c.port, 8091)
  assert.equal(c.host, '127.0.0.1')
  assert.equal(c.limits.maxConcurrent, 6)
  assert.equal(c.appBaseUrl, 'http://app:8080')
  assert.equal(c.limits.userDailyRequests, 200)
})

test('配了模型：地址去掉末尾的 /，默认外部模型、要用量', () => {
  const c = loadConfig({ ...DB, ASSISTANT_LLM_BASE_URL: 'https://llm.example/v1/', ASSISTANT_LLM_MODEL: 'qwen', ASSISTANT_LLM_API_KEY: 'k' })
  assert.deepEqual(c.llm, { baseUrl: 'https://llm.example/v1', apiKey: 'k', model: 'qwen', mode: 'external', streamUsage: true, timeoutMs: 90_000 })
})

test('填错的直接起不来，说清楚哪一项', () => {
  assert.throws(() => loadConfig({}), /ASSISTANT_DATABASE_URL/)
  assert.throws(() => loadConfig({ ...DB, ASSISTANT_LLM_BASE_URL: 'ftp://x', ASSISTANT_LLM_MODEL: 'm' }), /http/)
  assert.throws(() => loadConfig({ ...DB, ASSISTANT_USER_DAILY_REQUESTS: '0' }), /ASSISTANT_USER_DAILY_REQUESTS/)
  assert.throws(() => loadConfig({ ...DB, ASSISTANT_MAX_STEPS: 'abc' }), /ASSISTANT_MAX_STEPS/)
  assert.throws(() => loadConfig({ ...DB, ASSISTANT_LLM_BASE_URL: 'https://x/v1' }), /一起填/, '只填了地址：不当作没配，起不来')
  assert.throws(() => loadConfig({ ...DB, ASSISTANT_LLM_MODEL: 'm' }), /一起填/)
  assert.throws(() => loadConfig({ ...DB, ASSISTANT_LLM_BASE_URL: 'https://x/v1', ASSISTANT_LLM_MODEL: 'm', ASSISTANT_LLM_MODE: 'self_hosted' }), /ASSISTANT_LLM_MODE/, '拼错了不悄悄当成外部模型')
})

test('对话留几天：默认 7，最多 365，0 和小数起不来', () => {
  assert.equal(loadConfig({ ...DB }).retentionDays, 7)
  assert.equal(loadConfig({ ...DB, ASSISTANT_RETENTION_DAYS: '30' }).retentionDays, 30)
  assert.equal(loadConfig({ ...DB, ASSISTANT_RETENTION_DAYS: '9999' }).retentionDays, 365)
  assert.throws(() => loadConfig({ ...DB, ASSISTANT_RETENTION_DAYS: '0' }), /ASSISTANT_RETENTION_DAYS/)
  assert.throws(() => loadConfig({ ...DB, ASSISTANT_RETENTION_DAYS: '1.5' }), /ASSISTANT_RETENTION_DAYS/)
})

test('去 app 取管理后台配的模型（RFC 022 §7）：Key 去掉首尾空白，没有就是空；.env 没配模型时超时、stream_options 也照样读', () => {
  assert.equal(loadConfig({ ...DB, ASSISTANT_INTERNAL_KEY: ' k-1 ' }).internalKey, 'k-1')
  assert.equal(loadConfig({ ...DB }).internalKey, '')
  const c = loadConfig({ ...DB, ASSISTANT_LLM_STREAM_USAGE: 'false', ASSISTANT_LLM_TIMEOUT_SECONDS: '30' })
  assert.equal(c.llm, null)
  assert.equal(c.llmStreamUsage, false)
  assert.equal(c.llmTimeoutMs, 30_000)
})
