import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import type { AddressInfo } from 'node:net'
import { describe, test, type TestContext } from 'node:test'
import type { LlmConfig } from '../src/config.ts'
import { isDashScope, LlmError, OpenAiCompatible, readStream } from '../src/llm.ts'

/** 把几段文字当成网络上一块块到的流（故意从中间切开，验证跨块拼行） */
function streamOf(...pieces: string[]): ReadableStream<Uint8Array> {
  const enc = new TextEncoder()
  return new ReadableStream({
    start(controller) {
      for (const p of pieces) controller.enqueue(enc.encode(p))
      controller.close()
    },
  })
}

const sse = (obj: unknown) => `data: ${JSON.stringify(obj)}\n\n`

describe('读流', () => {
  test('文字一段段推出去；最后一块的用量记下', async () => {
    const deltas: string[] = []
    const body = sse({ choices: [{ delta: { content: '采购单' } }] }) + sse({ choices: [{ delta: { content: ' PO1 已审核' } }] })
      + sse({ choices: [], usage: { prompt_tokens: 321, completion_tokens: 12 } }) + 'data: [DONE]\n\n'
    const turn = await readStream(streamOf(body.slice(0, 17), body.slice(17, 60), body.slice(60)), (d) => deltas.push(d))
    assert.deepEqual(deltas, ['采购单', ' PO1 已审核'])
    assert.equal(turn.content, '采购单 PO1 已审核')
    assert.deepEqual(turn.usage, { promptTokens: 321, completionTokens: 12 })
    assert.deepEqual(turn.toolCalls, [])
  })

  test('工具调用分几块到：按 index 拼名字和参数，两个调用分开', async () => {
    const body = [
      sse({ choices: [{ delta: { tool_calls: [{ index: 0, id: 'a', function: { name: 'get_', arguments: '' } }] } }] }),
      sse({ choices: [{ delta: { tool_calls: [{ index: 0, function: { name: 'order', arguments: '{"id"' } }] } }] }),
      sse({ choices: [{ delta: { tool_calls: [{ index: 1, id: 'b', function: { name: 'list_stocks', arguments: '{}' } }] } }] }),
      sse({ choices: [{ delta: { tool_calls: [{ index: 0, function: { arguments: ':12}' } }] } }] }),
      'data: [DONE]\n\n',
    ].join('')
    const turn = await readStream(streamOf(body), () => undefined)
    assert.deepEqual(turn.toolCalls, [
      { id: 'a', type: 'function', function: { name: 'get_order', arguments: '{"id":12}' } },
      { id: 'b', type: 'function', function: { name: 'list_stocks', arguments: '{}' } },
    ])
    assert.equal(turn.usage, null, '接口没给用量时是 null')
  })

  test('\\r\\n 换行、没有 [DONE] 就断开，照样读完', async () => {
    const turn = await readStream(streamOf('data: {"choices":[{"delta":{"content":"好"}}]}\r\n\r\ndata: {"choices":[{"delta":{"content":"的"}}]}'), () => undefined)
    assert.equal(turn.content, '好的')
  })

  test('流里报错、不是 JSON：LlmError；对方的原话只在 detail（进日志），给用户的话不转述', async () => {
    await assert.rejects(readStream(streamOf(sse({ error: { message: 'quota exceeded for sk-abcdef123456' } })), () => undefined),
      (e) => e instanceof LlmError && !/quota/.test(e.message) && /quota exceeded for sk-\*\*\*/.test(e.detail))
    await assert.rejects(readStream(streamOf('data: {oops\n\n'), () => undefined), LlmError)
  })

  test('HTTP 200 却回了一个 JSON 错误（没有 data: 行）：报错，不当成空回答', async () => {
    await assert.rejects(readStream(streamOf('{"error":{"message":"insufficient_quota"}}'), () => undefined),
      (e) => e instanceof LlmError && /没有按流式返回/.test(e.message) && /insufficient_quota/.test(e.detail))
  })

  test('汉字的字节被切在两块之间：照样拼对', async () => {
    const bytes = new TextEncoder().encode(sse({ choices: [{ delta: { content: '采购单已审核' } }] }) + 'data: [DONE]\n\n')
    const cut = bytes.indexOf(0xe9) + 1 // 某个汉字的第一个字节之后
    const stream = new ReadableStream<Uint8Array>({ start(c) { c.enqueue(bytes.slice(0, cut)); c.enqueue(bytes.slice(cut)); c.close() } })
    assert.equal((await readStream(stream, () => undefined)).content, '采购单已审核')
  })

  test('工具调用不带 index：按 id 分开，不串在一起；也没有 id 的补一个，不重复', async () => {
    const body = [
      sse({ choices: [{ delta: { tool_calls: [{ id: 'c1', function: { name: 'list_orders', arguments: '{}' } }, { id: 'c2', function: { name: 'list_stocks', arguments: '{}' } }] } }] }),
      'data: [DONE]\n\n',
    ].join('')
    const turn = await readStream(streamOf(body), () => undefined)
    assert.deepEqual(turn.toolCalls.map((c) => [c.id, c.function.name]), [['c1', 'list_orders'], ['c2', 'list_stocks']])

    const noId = sse({ choices: [{ delta: { tool_calls: [{ index: 0, function: { name: 'list_orders', arguments: '{' } }] } }] })
      + sse({ choices: [{ delta: { tool_calls: [{ function: { arguments: '}' } }] } }] }) + 'data: [DONE]\n\n'
    const a = await readStream(streamOf(noId), () => undefined)
    const b = await readStream(streamOf(noId), () => undefined)
    assert.equal(a.toolCalls[0]!.function.arguments, '{}', '没 index 没 id 的片段接在上一个后面')
    assert.match(a.toolCalls[0]!.id, /^call_/)
    assert.notEqual(a.toolCalls[0]!.id, b.toolCalls[0]!.id)

    // 同一块里两个调用，index、id 都没有（审查 R-05）：上一个已经在拼参数、这一片又带名字，是下一个调用；名字分两片来的照样拼上
    const bare = sse({ choices: [{ delta: { tool_calls: [{ function: { name: 'list_', arguments: '' } }, { function: { name: 'orders', arguments: '{"a"' } }] } }] })
      + sse({ choices: [{ delta: { tool_calls: [{ function: { arguments: ':1}' } }, { function: { name: 'list_stocks', arguments: '{}' } }] } }] }) + 'data: [DONE]\n\n'
    const c = await readStream(streamOf(bare), () => undefined)
    assert.deepEqual(c.toolCalls.map((x) => [x.function.name, x.function.arguments]), [['list_orders', '{"a":1}'], ['list_stocks', '{}']])
  })
})

describe('思考（用户 11-30："卡住了"）', () => {
  test('思考的内容不给用户、不进回答：只数字数，第一次到时告诉调用方一次', async () => {
    let thinking = 0
    const deltas: string[] = []
    const body = sse({ choices: [{ delta: { reasoning_content: '用户问待办，' } }] }) + sse({ choices: [{ delta: { reasoning_content: '调 my_todos。' } }] })
      + sse({ choices: [{ delta: { reasoning: '（别家叫 reasoning）' } }] })
      + sse({ choices: [{ delta: { content: '没有待办' } }] }) + 'data: [DONE]\n\n'
    const turn = await readStream(streamOf(body), (d) => deltas.push(d), undefined, () => thinking++)
    assert.equal(thinking, 1)
    assert.deepEqual(deltas, ['没有待办'])
    assert.equal(turn.content, '没有待办')
    assert.equal(turn.reasoningChars, '用户问待办，调 my_todos。（别家叫 reasoning）'.length)
  })

  test('百炼的地址才认', () => {
    assert.equal(isDashScope('https://dashscope.aliyuncs.com/compatible-mode/v1'), true)
    assert.equal(isDashScope('https://dashscope-intl.aliyuncs.com/compatible-mode/v1'), true)
    assert.equal(isDashScope('https://api.openai.com/v1'), false)
    assert.equal(isDashScope('https://dashscope.aliyuncs.com.evil.example/v1'), false)
    assert.equal(isDashScope('http://10.0.0.8:8000/v1'), false)
    assert.equal(isDashScope('不是地址'), false)
  })

  const dashScope: LlmConfig = { baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1', apiKey: 'sk-test', model: 'qwen3.5-plus', mode: 'external', streamUsage: false, timeoutMs: 5000 }
  const ok = () => new Response(sse({ choices: [{ delta: { content: 'ok' } }] }) + 'data: [DONE]\n\n', { status: 200 })

  test('百炼：带 enable_thinking: false；别家不带', async () => {
    const bodies: Record<string, unknown>[] = []
    const impl = (async (_url: string, init: RequestInit) => {
      bodies.push(JSON.parse(String(init.body)))
      return ok()
    }) as unknown as typeof fetch
    await new OpenAiCompatible(dashScope, impl).chat([], [], () => undefined, new AbortController().signal)
    await new OpenAiCompatible({ ...dashScope, baseUrl: 'https://llm.test/v1' }, impl).chat([], [], () => undefined, new AbortController().signal)
    assert.equal(bodies[0]!.enable_thinking, false)
    assert.equal('enable_thinking' in bodies[1]!, false)
  })

  test('只会思考的模型不认（400）：去掉再问一次，以后都不带；去掉也 400 的照原样报、下次还带', async () => {
    const bodies: Record<string, unknown>[] = []
    const thinkingOnly = (async (_url: string, init: RequestInit) => {
      const body = JSON.parse(String(init.body)) as Record<string, unknown>
      bodies.push(body)
      if ('enable_thinking' in body) return new Response(JSON.stringify({ error: { message: 'enable_thinking is restricted to True' } }), { status: 400 })
      return ok()
    }) as unknown as typeof fetch
    const llm = new OpenAiCompatible(dashScope, thinkingOnly)
    assert.equal((await llm.chat([], [], () => undefined, new AbortController().signal)).content, 'ok')
    assert.equal((await llm.chat([], [], () => undefined, new AbortController().signal)).content, 'ok')
    assert.deepEqual(bodies.map((b) => 'enable_thinking' in b), [true, false, false])

    bodies.length = 0
    const alwaysBad = (async (_url: string, init: RequestInit) => {
      bodies.push(JSON.parse(String(init.body)))
      return new Response(JSON.stringify({ error: { message: 'messages too long' } }), { status: 400 })
    }) as unknown as typeof fetch
    const other = new OpenAiCompatible(dashScope, alwaysBad)
    await assert.rejects(other.chat([], [], () => undefined, new AbortController().signal), (e) => e instanceof LlmError && e.status === 400)
    await assert.rejects(other.chat([], [], () => undefined, new AbortController().signal), LlmError)
    assert.deepEqual(bodies.map((b) => 'enable_thinking' in b), [true, false, true, false])
  })
})

describe('调模型', () => {
  const config: LlmConfig = { baseUrl: 'https://llm.test/v1', apiKey: 'sk-test', model: 'm1', mode: 'external', streamUsage: true, timeoutMs: 5000 }

  test('发出去的只有模型名、消息、工具、流式这几项；Key 在请求头', async () => {
    let sent: { url: string; init: RequestInit } | null = null
    const impl = (async (url: string, init: RequestInit) => {
      sent = { url, init }
      return new Response(sse({ choices: [{ delta: { content: 'ok' } }] }) + 'data: [DONE]\n\n', { status: 200 })
    }) as unknown as typeof fetch
    const turn = await new OpenAiCompatible(config, impl).chat([{ role: 'user', content: '你好' }], [], () => undefined, new AbortController().signal)
    assert.equal(turn.content, 'ok')
    assert.equal(sent!.url, 'https://llm.test/v1/chat/completions')
    assert.deepEqual(JSON.parse(String(sent!.init.body)), { model: 'm1', messages: [{ role: 'user', content: '你好' }], stream: true, stream_options: { include_usage: true } })
    assert.equal((sent!.init.headers as Record<string, string>).Authorization, 'Bearer sk-test')
  })

  test('最后一轮：tool_choice 是 none；没有工具时不带 tools 和 tool_choice', async () => {
    const bodies: Record<string, unknown>[] = []
    const impl = (async (_url: string, init: RequestInit) => {
      bodies.push(JSON.parse(String(init.body)))
      return new Response('data: [DONE]\n\n', { status: 200 })
    }) as unknown as typeof fetch
    const llm = new OpenAiCompatible(config, impl)
    const tool = { type: 'function' as const, function: { name: 'x', description: 'x', parameters: {} } }
    await llm.chat([], [tool], () => undefined, new AbortController().signal, { toolChoice: 'none' })
    await llm.chat([], [], () => undefined, new AbortController().signal, { toolChoice: 'none' })
    assert.equal(bodies[0]!.tool_choice, 'none')
    assert.equal('tool_choice' in bodies[1]!, false)
  })

  test('接口回 4xx / 5xx：给用户按类别说一句，不转述对方原话（可能带 Key 片段）；原话打码进 detail', async () => {
    const reply = (status: number, message: string) => (async () => new Response(JSON.stringify({ error: { message } }), { status })) as unknown as typeof fetch
    const ask = (impl: typeof fetch) => new OpenAiCompatible(config, impl).chat([], [], () => undefined, new AbortController().signal)
    await assert.rejects(ask(reply(401, 'Incorrect API key provided: sk-abcd1234efgh')),
      (e) => e instanceof LlmError && e.status === 401 && /Key/.test(e.message) && !/sk-/.test(e.message) && /sk-\*\*\*/.test(e.detail) && !e.detail.includes('abcd1234'))
    await assert.rejects(ask(reply(404, 'model not found')), (e) => e instanceof LlmError && /找不到配置的模型/.test(e.message) && /model not found/.test(e.detail))
    await assert.rejects(ask(reply(429, 'rate limited')), /太忙/)
    await assert.rejects(ask(reply(502, 'upstream 10.0.0.5 down')), (e) => e instanceof LlmError && !e.message.includes('10.0.0.5'))
  })

  test('出错时对方回一个特别大的页面：只读前 4KB', async () => {
    let pulled = 0
    const huge = new ReadableStream<Uint8Array>({
      pull(c) {
        pulled++
        c.enqueue(new Uint8Array(64 * 1024).fill(0x61))
        if (pulled > 1000) c.close()
      },
    })
    const impl = (async () => new Response(huge, { status: 500 })) as unknown as typeof fetch
    await assert.rejects(new OpenAiCompatible(config, impl).chat([], [], () => undefined, new AbortController().signal), LlmError)
    assert.ok(pulled < 5, `读了 ${pulled} 块`)
  })

  const idleMs = 900

  async function streamClient(context: TestContext, mode: 'slow' | 'drop' | 'steady' | 'drip') {
    const server = createServer((_request, res) => {
      res.writeHead(200, { 'Content-Type': 'text/event-stream' })
      const send = (content: string) => res.write(sse({ choices: [{ delta: { content } }] }))
      if (mode === 'slow' || mode === 'drop') {
        send('先说一半')
        return
      }
      let count = 1
      send(String(count))
      const timer = setInterval(() => {
        if (mode === 'steady' && count === 6) {
          clearInterval(timer)
          res.end('data: [DONE]\n\n')
          return
        }
        send(String(++count))
      }, mode === 'steady' ? 200 : 90)
      res.on('close', () => clearInterval(timer))
    })
    await new Promise<void>(resolve => server.listen(0, '127.0.0.1', resolve))
    context.after(() => {
      server.closeAllConnections()
      server.close()
    })
    const port = (server.address() as AddressInfo).port
    const client = new OpenAiCompatible({ ...config, baseUrl: `http://127.0.0.1:${port}/${mode}`, timeoutMs: idleMs })
    return { client, server }
  }

  const timedOut = (error: unknown) => error instanceof LlmError && /太久没回应/.test(error.message)

  test('流读到一半卡住：从最后一段算空闲超时', async context => {
    const { client } = await streamClient(context, 'slow')
    const deltas: string[] = []
    let received = 0
    await assert.rejects(client.chat([], [], text => {
      received = performance.now()
      deltas.push(text)
    }, context.signal), timedOut)
    assert.deepEqual(deltas, ['先说一半'])
    const silence = performance.now() - received
    assert.ok(silence >= idleMs * 0.9 && silence < idleMs * 2, `停了 ${silence}ms`)
  })

  test('流读到一半连接断开：报连接错误，不是超时', async context => {
    const { client, server } = await streamClient(context, 'drop')
    await assert.rejects(client.chat([], [], () => server.closeAllConnections(), context.signal),
      error => error instanceof LlmError && /连接断了/.test(error.message))
  })

  test('持续吐字：整段回答比空闲时限长也能读完', async context => {
    const { client } = await streamClient(context, 'steady')
    const started = performance.now()
    const answer = await client.chat([], [], () => undefined, context.signal)
    assert.equal(answer.content, '123456')
    assert.ok(performance.now() - started > idleMs)
  })

  test('持续滴字：没停过也会在三倍总时限处中止（审查 R-04）', async context => {
    const { client } = await streamClient(context, 'drip')
    const started = performance.now()
    let last = started
    await assert.rejects(client.chat([], [], () => { last = performance.now() }, context.signal), timedOut)
    const ended = performance.now()
    const took = ended - started
    assert.ok(took >= idleMs * 2.9 && took < idleMs * 4, `用了 ${took}ms`)
    assert.ok(ended - last < idleMs, `最后一段距超时 ${ended - last}ms`)
  })

  test('连不上：LlmError（用户停止的不算，原样抛出）', async () => {
    const down = (async () => { throw new TypeError('fetch failed') }) as unknown as typeof fetch
    await assert.rejects(new OpenAiCompatible(config, down).chat([], [], () => undefined, new AbortController().signal), /连接断了/)
    const stopped = new AbortController()
    stopped.abort()
    const abortAware = (async (_u: string, init: RequestInit) => { init.signal?.throwIfAborted(); throw new Error('不该到这') }) as unknown as typeof fetch
    await assert.rejects(new OpenAiCompatible(config, abortAware).chat([], [], () => undefined, stopped.signal), (e) => !(e instanceof LlmError))
  })
})
