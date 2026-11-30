import type { LlmConfig } from './config.ts'
import { OpenAiCompatible, type LlmProvider } from './llm.ts'

/**
 * 现在用哪个模型（RFC 022 §7，用户 11-30："Ai功能和识别功能是一个开关（同一个key）"）：
 * 模型的地址、Key、模型名在管理后台 › AI 功能 里填（和对账单识别共用一个 Key），助手最多 5 秒去 app 取一次，改了不用重启。
 * app 那边没填助手的模型时，用 .env 里的 ASSISTANT_LLM_*（以前装的照旧能用）。
 *
 * 取的地址 GET <app>/internal/assistant/llm 不在 /api/ 下，Nginx 不转，只有 compose 内部网络里能调；
 * 还要带 X-Internal-Key（.env 的 ASSISTANT_INTERNAL_KEY，app 和助手拿到同一个）。没有这个 Key（开发环境）就只用 .env 的。
 * 取不到（app 在重启、超时）：用上一次取到的，没取到过就用 .env 的；过 2 秒再试
 */

export interface ResolvedLlm {
  config: LlmConfig
  provider: LlmProvider
}

export interface LlmSourceOptions {
  appBaseUrl: string
  /** 空：不去 app 取，只用 envConfig */
  internalKey: string
  /** .env 里配的；没配是 null */
  envConfig: LlmConfig | null
  /** 从 app 取到的配置也用这两项（.env 里的 ASSISTANT_LLM_STREAM_USAGE、ASSISTANT_LLM_TIMEOUT_SECONDS） */
  streamUsage: boolean
  timeoutMs: number
  /** 取到了隔多久再取（默认 5 秒） */
  ttlMs?: number
  /** 没取到隔多久再试 */
  retryMs?: number
  fetchImpl?: typeof fetch
  makeProvider?: (config: LlmConfig) => LlmProvider
  log?: (level: 'INFO' | 'ERROR', msg: string, extra?: Record<string, unknown>) => void
  now?: () => number
}

interface AppLlm {
  baseUrl?: unknown
  apiKey?: unknown
  model?: unknown
  mode?: unknown
}

export class LlmSource {
  private readonly opts: Required<Omit<LlmSourceOptions, 'envConfig'>> & { envConfig: LlmConfig | null }
  private cached: { until: number; config: LlmConfig | null } | null = null
  private inflight: Promise<LlmConfig | null> | null = null
  private made: { key: string; provider: LlmProvider } | null = null
  /** 上一次没取到：只在"开始取不到""又取到了"时各记一行日志 */
  private failing = false

  constructor(options: LlmSourceOptions) {
    this.opts = {
      ttlMs: 5_000,
      retryMs: 2_000,
      fetchImpl: fetch,
      makeProvider: (c) => new OpenAiCompatible(c),
      log: () => {},
      now: Date.now,
      ...options,
      appBaseUrl: options.appBaseUrl.replace(/\/+$/, ''),
      internalKey: options.internalKey.trim(),
    }
  }

  /** 现在的模型；没配是 null（问话回"还没有配置模型"）。Key 没变就用同一个 provider */
  async resolve(): Promise<ResolvedLlm | null> {
    const config = await this.current()
    if (!config) return null
    const key = [config.baseUrl, config.apiKey, config.model, config.streamUsage, config.timeoutMs].join('\n')
    if (this.made?.key !== key) this.made = { key, provider: this.opts.makeProvider(config) }
    return { config, provider: this.made.provider }
  }

  private async current(): Promise<LlmConfig | null> {
    if (!this.opts.internalKey) return this.opts.envConfig
    if (this.cached && this.opts.now() < this.cached.until) return this.cached.config
    this.inflight ??= this.fetchConfig().finally(() => {
      this.inflight = null
    })
    return this.inflight
  }

  private async fetchConfig(): Promise<LlmConfig | null> {
    try {
      const res = await this.opts.fetchImpl(`${this.opts.appBaseUrl}/internal/assistant/llm`, {
        headers: { 'X-Internal-Key': this.opts.internalKey, Accept: 'application/json' },
        signal: AbortSignal.timeout(3_000),
      })
      const body = (await res.json().catch(() => null)) as { code?: unknown; data?: AppLlm | null } | null
      if (!res.ok || body?.code !== 0) throw new Error(`HTTP ${res.status}${typeof body?.code === 'number' ? `，code ${body.code}` : ''}`)
      const config = this.fromApp(body.data ?? null) ?? this.opts.envConfig
      this.cached = { until: this.opts.now() + this.opts.ttlMs, config }
      if (this.failing) this.opts.log('INFO', 'llm config fetched again')
      this.failing = false
      return config
    } catch (e) {
      if (!this.failing) {
        // 不带 Key：只说哪一步不通
        this.opts.log('ERROR', 'llm config fetch failed', { error: e instanceof Error ? e.message : String(e) })
      }
      this.failing = true
      const fallback = this.cached ? this.cached.config : this.opts.envConfig
      this.cached = { until: this.opts.now() + this.opts.retryMs, config: fallback }
      return fallback
    }
  }

  /** app 回的不像样（缺地址、缺模型名、地址不是 http）当没配 */
  private fromApp(d: AppLlm | null): LlmConfig | null {
    if (!d || typeof d.baseUrl !== 'string' || typeof d.model !== 'string' || !d.model.trim()) return null
    const baseUrl = d.baseUrl.trim().replace(/\/+$/, '')
    if (!/^https?:\/\/\S+$/.test(baseUrl)) return null
    return {
      baseUrl,
      apiKey: typeof d.apiKey === 'string' ? d.apiKey : '',
      model: d.model.trim(),
      mode: d.mode === 'self-hosted' ? 'self-hosted' : 'external',
      streamUsage: this.opts.streamUsage,
      timeoutMs: this.opts.timeoutMs,
    }
  }
}
