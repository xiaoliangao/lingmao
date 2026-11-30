import { readFile } from 'node:fs/promises'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { AppClient } from './appClient.ts'
import { loadConfig } from './config.ts'
import { LlmSource } from './llmSource.ts'
import { buildServer } from './server.ts'
import { Store } from './store.ts'
import { buildTools, parseWhitelist, type OpenApiDoc } from './tools.ts'

/**
 * 启动顺序：读配置 → 执行助手自己的迁移 → 按白名单从 openapi.json 生成工具（不合规起不来）→ 开端口。
 * 收到 SIGTERM（docker stop）先不接新请求，等正在答的说完（最多 15 秒，没答完的中止并记下）再退
 */

const here = dirname(fileURLToPath(import.meta.url))
// 源码（src/）和编译后（dist/）都在包目录下一层，迁移在包目录的 migrations/
const packageDir = join(here, '..')

function log(level: 'INFO' | 'ERROR', msg: string, extra: Record<string, unknown> = {}): void {
  const line = JSON.stringify({ time: new Date().toISOString(), level, msg, ...extra })
  if (level === 'ERROR') console.error(line)
  else console.log(line)
}

async function main(): Promise<void> {
  const config = loadConfig(process.env)
  const store = new Store(config.databaseUrl)
  const applied = await store.migrate(join(packageDir, 'migrations'))
  if (applied.length > 0) log('INFO', 'migrated', { applied })

  const doc = JSON.parse(await readFile(config.openapiPath, 'utf8')) as OpenApiDoc
  const tools = buildTools(doc, parseWhitelist(await readFile(config.toolsPath, 'utf8')))
  const app = new AppClient(config.appBaseUrl)
  // 模型优先用管理后台 › AI 功能 里填的（去 app 取，几秒跟上），没填用 .env 的（RFC 022 §7）
  const llm = new LlmSource({
    appBaseUrl: config.appBaseUrl,
    internalKey: config.internalKey,
    envConfig: config.llm,
    streamUsage: config.llmStreamUsage,
    timeoutMs: config.llmTimeoutMs,
    log,
  })

  const { server, shutdown } = buildServer({
    chat: { app, store, tools, limits: config.limits, systemName: config.systemName },
    llm: () => llm.resolve(),
    app,
    store,
    retentionDays: config.retentionDays,
  })
  // requestTimeout 只管"收完请求"（请求头 + 请求体）的时间，不管往外推回答：一句答多久都不受它限制；
  // 设短一点，慢慢发请求体的连接 30 秒就断
  server.requestTimeout = 30_000
  server.headersTimeout = 30_000
  server.keepAliveTimeout = 65_000
  server.listen(config.port, config.host, () => {
    log('INFO', 'started', {
      host: config.host,
      port: config.port,
      tools: tools.length,
      // 管理后台配的模型问的时候才去取；这里只记 .env 里有没有、能不能去 app 取
      envModel: config.llm ? { mode: config.llm.mode, host: new URL(config.llm.baseUrl).hostname, model: config.llm.model } : null,
      modelFromApp: config.internalKey !== '',
      retentionDays: config.retentionDays,
    })
  })

  // 过期的对话：启动时删一次，之后每小时一次
  const purge = () =>
    store
      .purgeConversations(config.retentionDays)
      .then((n) => n > 0 && log('INFO', 'purged', { conversations: n, olderThanDays: config.retentionDays }))
      .catch((e: unknown) => log('ERROR', 'purge failed', { error: e instanceof Error ? e.message : String(e) }))
  void purge()
  const purgeTimer = setInterval(() => void purge(), 60 * 60_000)
  purgeTimer.unref()

  // docker stop 先发 SIGTERM，compose.yml 里等 25 秒再强杀：正在答的等 15 秒，没答完的中止并记下，再关库连接
  let stopping = false
  const stop = (signal: string) => {
    if (stopping) return
    stopping = true
    log('INFO', 'stopping', { signal })
    clearInterval(purgeTimer)
    const force = setTimeout(() => process.exit(0), 22_000)
    force.unref()
    shutdown(15_000)
      .then(() => store.close())
      .catch((e: unknown) => log('ERROR', 'stop failed', { error: String(e) }))
      .finally(() => process.exit(0))
  }
  process.on('SIGTERM', () => stop('SIGTERM'))
  process.on('SIGINT', () => stop('SIGINT'))
}

main().catch((e: unknown) => {
  log('ERROR', 'start failed', { error: e instanceof Error ? e.message : String(e) })
  process.exit(1)
})
