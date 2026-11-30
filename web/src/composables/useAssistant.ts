import { computed, effectScope, reactive, watch } from 'vue'
import { AssistantError, assistantApi } from '@/api/assistant'
import { authApi } from '@/api/auth'
import { useUserStore } from '@/stores/user'
import type { AssistantConversation, AssistantEvent, AssistantInfo, AssistantMessage, AssistantSuggestion } from '@/types/assistant'
import { ApiError } from '@/utils/request'
import { onSessionChanged, sessionChanged } from '@/utils/token'

/**
 * 智能助手的状态和动作（docs/api/08-智能助手.md）。模块级单例：右下角的图标、⌘K、对话卡片共用一份；
 * 切页签、去管理后台再回来，对话都还在。退出登录、换了人（别的页签登录了别人）时全部清掉。
 *
 *   const assistant = useAssistant()
 *   assistant.enabled        出不出入口（AI 开关开着、有 assistant:chat:use；只管显示，拦截在后端）
 *   assistant.state.open     对话卡片开着没有（关着显示右下角的图标）；toggle() / show() / hide()
 *   assistant.state.unread   收起来的时候答完了一句：图标上亮个点，打开就灭
 *   assistant.ask('PO… 审了没有')   打开卡片、发出这句话（在答的时候不发、放进输入框，返回 false）
 *
 * 令牌：用登录身份换的 30 分钟助手令牌，只放内存；剩不到 5 分钟先换新的，助手服务回 401 再换一次重发。
 * 回答：答的过程中 turn.draft 是模型的原话（只能当纯文本显示），答完 turn.answer 是处理过的全文（交给 AssistantAnswer 渲染）
 */
export const ASSISTANT_PERM = 'assistant:chat:use'
/** 一句话最多几个字（助手服务也卡这个数） */
export const MAX_QUESTION = 2000

export interface ToolStep {
  name: string
  /** 查的是什么（"物料库存""采购单详情"） */
  label: string
  /** stopped：这句停了、断了，它没查完 */
  status: 'running' | 'ok' | 'failed' | 'stopped'
  /** 查到几行；不是列表的是 null */
  rows: number | null
}

export interface ChatTurn {
  id: number
  question: string
  /** 答的过程中模型的原话：没处理过，只能当纯文本 */
  draft: string
  /** 答完处理过的全文：只有它能交给 AssistantAnswer 渲染 */
  answer: string | null
  tools: ToolStep[]
  error: string | null
  state: 'asking' | 'done' | 'failed' | 'stopped'
  /** 什么时候问的（Date.now()）：等着的时候显示过了几秒 */
  startedAt: number
  /** 模型正在思考（这一轮收到了 thinking，还没开始查、没出字） */
  thinking: boolean
}

/** unknown：还没查过；down：没启动、连不上；noModel：起了但没配模型 */
export type AssistantStatus = 'unknown' | 'up' | 'noModel' | 'down'

const state = reactive({
  open: false,
  /** 收起来的时候答完了（或没答成）一句，还没看 */
  unread: false,
  status: 'unknown' as AssistantStatus,
  /** 用不了的原因，卡片里显示 */
  statusMessage: '',
  checking: false,
  checkedAt: 0,
  /** 模型是外部的还是内网的：空白页上说一句数据去哪 */
  mode: null as AssistantInfo['model']['mode'] | null,
  /** 对话留几天（最近的对话下面写一句）；还没问到是 null */
  retentionDays: null as number | null,
  turns: [] as ChatTurn[],
  conversationId: null as string | null,
  /** 在答：一次只答一句 */
  busy: false,
  /** 输入框里还没发的话：收起来再打开还在 */
  draft: '',
  history: [] as AssistantConversation[],
  historyLoading: false,
  /** 最近的对话列表没加载出来（显示在下拉里） */
  historyError: '',
  /** 点开的对话没打开（显示在卡片里） */
  openError: '',
  /** 推荐给这个人的问题：卡片空着时列几句、输入时 Tab 补全；取不到是空的（不提示） */
  suggestions: [] as AssistantSuggestion[],
  /** 这次打开页面以来问过的话（开了新对话也记着）：推荐时排到后面，不老推同一句 */
  asked: [] as string[],
})

let token: { value: string; expiresAt: number } | null = null
let controller: AbortController | null = null
/** 每次清空（退出、换人）加一：清空以前发出去的请求回来了，结果不要，令牌也不要 */
let generation = 0
/** 卡片里显示的是哪一段对话：问新的、点"新对话"、打开历史都加一，慢回来的旧请求不覆盖（审查 T-c5c68e #4） */
let viewSeq = 0
/** 最近的对话列表：每次加载加一，只认最后一次的 */
let historySeq = 0
/** 正在打开（请求还在路上）的对话 id：删它时要作废那次打开 */
let openingId: string | null = null
/** 推荐的问题：每次取加一，只认最后一次；取到的时间，5 分钟内打开卡片不再取（待办的件数会变） */
let suggestSeq = 0
let suggestedAt = 0
/** 正在取推荐（快速开关卡片不重复取） */
let suggesting = false
/** 最近的对话取到的时间：打开卡片时也取（问过的推荐排后面要用它，刷新页面后 asked 是空的），5 分钟内不再取 */
let historyAt = 0
const SUGGEST_TTL = 5 * 60_000
/** 正在换的令牌：同时要令牌的（打开卡片时取推荐、取最近的对话，⌘K 问助手）共用一次请求，不各换一张 */
let pendingToken: { gen: number; promise: Promise<string> } | null = null
/** 这一代删掉的对话：删之前发出去的"最近的对话"晚回来，列表里还有它，写回时去掉（agy 审查 T-c6b159 #1） */
const deleted = new Set<string>()
let seq = 0
let wired = false

/** 清空、换了人以后回来的请求：不写回、不提示 */
class Stale extends Error {}

function reset() {
  generation++
  viewSeq++
  historySeq++
  suggestSeq++
  suggestedAt = 0
  suggesting = false
  historyAt = 0
  pendingToken = null
  deleted.clear()
  openingId = null
  controller?.abort()
  controller = null
  token = null
  Object.assign(state, {
    open: false, unread: false, status: 'unknown', statusMessage: '', checking: false, checkedAt: 0, mode: null, retentionDays: null,
    turns: [], conversationId: null, busy: false, draft: '', history: [], historyLoading: false, historyError: '', openError: '', suggestions: [], asked: [],
  })
}

/** 退出登录、换了人时清空；打开卡片就算看过了。挂在独立的作用域里：卡片、图标卸载了（去管理后台）也一直管着 */
function wire() {
  if (wired) return
  wired = true
  const user = useUserStore()
  effectScope(true).run(() => {
    watch(
      () => user.info?.id ?? null,
      (now, before) => {
        if (now !== before) reset()
      },
    )
    watch(
      () => state.open,
      (open) => {
        if (!open) return
        state.unread = false
        if (state.status === 'down') return
        void loadSuggestions()
        prefetchHistory()
      },
    )
  })
  onSessionChanged(reset)
}

/**
 * 拿助手令牌。gen 是发起时的那一代：换令牌的请求在路上时退出了、别的页签换了人，回来的令牌是上一个人的，
 * 不写进缓存、抛 Stale（审查 T-c5c68e #1）。signal：点"停止"连换令牌一起停。
 * replace：助手服务回 401 拒掉的那张。几个请求同时被拒，只换一次：缓存里已经是别的（别人刚换好的）就直接用，
 * 正在换的就跟着等（被拒的那张早换好了，路上这次一定是更新的），不清掉刚换好的（agy 审查 T-c6b159 #2）
 */
async function freshToken(replace: string | null, gen: number, signal?: AbortSignal): Promise<string> {
  if (gen !== generation || sessionChanged()) throw new Stale()
  if (token && token.value !== replace && token.expiresAt - Date.now() > 5 * 60_000) return token.value
  if (pendingToken?.gen === gen) return abortable(pendingToken.promise, signal)
  token = null
  // 换令牌的请求不跟着谁的"停止"断：别人也在等它；点了停止的只是不再等（abortable）
  const promise = (async () => {
    const got = await authApi.assistantToken({ silent: true })
    if (gen !== generation || sessionChanged()) throw new Stale()
    const at = Date.parse(got.expiresAt)
    token = { value: got.token, expiresAt: Number.isFinite(at) ? at : Date.now() + 25 * 60_000 }
    return token.value
  })()
  pendingToken = { gen, promise }
  promise.then(
    () => pendingToken?.promise === promise && (pendingToken = null),
    () => pendingToken?.promise === promise && (pendingToken = null),
  )
  return abortable(promise, signal)
}

/** 等 promise，signal 断了就不等了（promise 本身照跑） */
function abortable<T>(promise: Promise<T>, signal?: AbortSignal): Promise<T> {
  if (!signal) return promise
  if (signal.aborted) return Promise.reject(new DOMException('停止了', 'AbortError'))
  return new Promise<T>((resolve, reject) => {
    const onAbort = () => reject(new DOMException('停止了', 'AbortError'))
    signal.addEventListener('abort', onAbort, { once: true })
    promise.then(
      (v) => {
        signal.removeEventListener('abort', onAbort)
        resolve(v)
      },
      (e: unknown) => {
        signal.removeEventListener('abort', onAbort)
        reject(e)
      },
    )
  })
}

/** 带着令牌调一次，助手服务回 401（令牌过期、换它的登录退出了）就换一张再调一次；已经清空了就不再换 */
async function withToken<T>(gen: number, call: (token: string) => Promise<T>): Promise<T> {
  const tok = await freshToken(null, gen)
  try {
    return await call(tok)
  } catch (e) {
    if (!(e instanceof AssistantError) || e.status !== 401) throw e
    return call(await freshToken(tok, gen))
  }
}

function messageOf(e: unknown, fallback: string): string {
  return e instanceof AssistantError || e instanceof ApiError ? e.message : fallback
}

async function checkHealth(force = false) {
  if (state.checking) return
  if (!force && state.status !== 'unknown' && Date.now() - state.checkedAt < 30_000) return
  const gen = generation
  state.checking = true
  try {
    const [health, info] = await Promise.all([assistantApi.health(), assistantApi.info().catch(() => null)])
    if (gen !== generation) return
    state.mode = info?.model.mode ?? null
    state.retentionDays = info?.retentionDays ?? null
    state.status = health.model === 'configured' ? 'up' : 'noModel'
    state.statusMessage = health.model === 'configured' ? '' : '还没有配置模型，请联系管理员'
    // 服务恢复了（卡片里点了"再试一次"）：打开着、还没取到的，推荐和最近的对话补取一次
    if (state.open && state.status === 'up') {
      void loadSuggestions()
      prefetchHistory()
    }
  } catch (e) {
    if (gen !== generation) return
    state.status = 'down'
    state.statusMessage = messageOf(e, '连不上智能助手')
  } finally {
    if (gen === generation) {
      state.checking = false
      state.checkedAt = Date.now()
    }
  }
}

function onEvent(turn: ChatTurn, ev: AssistantEvent) {
  switch (ev.event) {
    case 'meta':
      state.conversationId = ev.data.conversationId
      break
    case 'thinking':
      turn.thinking = true
      break
    case 'tool':
      turn.thinking = false
      if (ev.data.status === 'running') {
        turn.tools.push({ name: ev.data.name, label: ev.data.label || ev.data.name, status: 'running', rows: null })
      } else {
        // 工具一个接一个查：查完的是最近一条同名、还在查的
        for (let i = turn.tools.length - 1; i >= 0; i--) {
          const step = turn.tools[i]!
          if (step.name === ev.data.name && step.status === 'running') {
            step.status = ev.data.status
            step.rows = ev.data.rows ?? null
            break
          }
        }
      }
      break
    case 'delta':
      turn.thinking = false
      turn.draft += ev.data.text
      break
    case 'done':
      turn.answer = ev.data.text
      turn.state = 'done'
      break
    case 'error':
      turn.error = ev.data.message
      turn.state = 'failed'
      break
  }
}

function fail(turn: ChatTurn, message: string) {
  turn.error = message
  turn.state = 'failed'
}

async function run(turn: ChatTurn, question: string, signal: AbortSignal, gen: number) {
  let rejected: string | null = null
  for (let attempt = 0; attempt < 2; attempt++) {
    let tok: string
    try {
      tok = await freshToken(rejected, gen, signal)
    } catch (e) {
      if (e instanceof Stale || gen !== generation) return
      if (signal.aborted) turn.state = 'stopped'
      else fail(turn, messageOf(e, '换不到助手的令牌，稍后再试'))
      return
    }
    if (gen !== generation) return
    if (signal.aborted) {
      turn.state = 'stopped'
      return
    }
    let ended = false
    try {
      await assistantApi.chat(tok, { message: question, conversationId: state.conversationId }, (ev) => {
        // 清空了、点了"新对话"：这一问已经不在页面上，后面到的事件（比如 meta 带的对话 id）不要
        if (gen !== generation || !state.turns.includes(turn)) return
        onEvent(turn, ev)
        if (ev.event === 'done' || ev.event === 'error') ended = true
      }, signal)
      if (gen === generation && !ended) {
        if (signal.aborted) turn.state = 'stopped'
        else fail(turn, '连接断了，这句没答完，再问一次')
      }
      return
    } catch (e) {
      if (gen !== generation) return
      if (signal.aborted) {
        turn.state = turn.state === 'asking' ? 'stopped' : turn.state
        return
      }
      if (e instanceof AssistantError) {
        if (e.status === 401 && attempt === 0) {
          rejected = tok
          continue
        }
        if (e.status === 404 && state.conversationId) {
          state.conversationId = null
          fail(turn, '这个对话找不到了，已经换成新对话，再问一次')
          return
        }
        // 没启动、没配模型、在重启：重新查一下服务，入口跟着标"暂时用不了"
        if (e.status === 502 || e.status === 503) void checkHealth(true)
        fail(turn, e.message)
        return
      }
      fail(turn, '连接断了，这句没答完，再问一次')
      return
    }
  }
}

/**
 * 打开卡片、发出这句话。空的不发；上一句还在答的（⌘K 里问的时候卡片可能收着），卡片照样打开、
 * 这句放进输入框等着（输入框里已经有字的不覆盖），返回 false（审查 T-c5c68e #8）
 */
async function ask(text: string): Promise<boolean> {
  const question = text.trim()
  if (!question) return false
  state.open = true
  void checkHealth()
  if (state.busy) {
    if (!state.draft.trim()) state.draft = question
    return false
  }
  viewSeq++
  state.openError = ''
  state.turns.push({ id: ++seq, question, draft: '', answer: null, tools: [], error: null, state: 'asking', startedAt: Date.now(), thinking: false })
  if (!state.asked.includes(question)) state.asked.push(question)
  const turn = state.turns[state.turns.length - 1]! // 拿响应式的那份，改了页面才跟着变
  const gen = generation
  const ctrl = new AbortController()
  controller = ctrl
  state.busy = true
  try {
    await run(turn, question, ctrl.signal, gen)
  } finally {
    if (gen === generation) {
      state.busy = false
      if (controller === ctrl) controller = null
      // 停了、断了：还在转圈的工具收个尾（服务端中止时不再发它的 ok / failed，审查 T-c5c68e #5）
      for (const step of turn.tools) {
        if (step.status === 'running') step.status = turn.state === 'failed' ? 'failed' : 'stopped'
      }
      if (turn.state === 'asking') turn.state = 'stopped'
      if (!state.open && turn.state !== 'stopped') state.unread = true
    }
  }
  return true
}

/** 停掉正在答的（助手服务那边跟着取消模型调用，这句记成"用户中途停止"） */
function stop() {
  controller?.abort()
}

function newChat() {
  stop()
  viewSeq++
  state.turns = []
  state.conversationId = null
  state.openError = ''
}

/** 取推荐的问题（打开卡片时）。取不到不提示：卡片里少几句推荐而已，问话照常 */
async function loadSuggestions() {
  if (suggesting || Date.now() - suggestedAt < SUGGEST_TTL) return
  const gen = generation
  const mine = ++suggestSeq
  suggesting = true
  try {
    const list = await withToken(gen, (tok) => assistantApi.suggestions(tok))
    if (gen !== generation || mine !== suggestSeq || sessionChanged()) return
    state.suggestions = list
    suggestedAt = Date.now()
  } catch {
    // 服务没起、换令牌失败：不推荐
  } finally {
    if (mine === suggestSeq) suggesting = false
  }
}

/** 打开卡片、服务恢复时顺带取最近的对话：正在取的不再发一次，5 分钟内取过的不重取（agy 审查 T-c6b159 #3）。点开下拉是 loadHistory，总是重取 */
function prefetchHistory() {
  if (!state.historyLoading && Date.now() - historyAt >= SUGGEST_TTL) void loadHistory()
}

async function loadHistory() {
  const gen = generation
  const mine = ++historySeq
  const latest = () => gen === generation && mine === historySeq
  state.historyLoading = true
  state.historyError = ''
  try {
    const list = await withToken(gen, (tok) => assistantApi.conversations(tok))
    // 别的页签换了人、通知还没到：sessionChanged() 当场查出来并清空，不把上一个人的对话写进来（agy 审查 T-c6b159 #4）
    if (latest() && !sessionChanged()) {
      state.history = deleted.size ? list.filter((c) => !deleted.has(c.id)) : list
      historyAt = Date.now()
    }
  } catch (e) {
    if (latest() && !(e instanceof Stale) && !sessionChanged()) state.historyError = messageOf(e, '最近的对话没加载出来')
  } finally {
    if (latest()) state.historyLoading = false
  }
}

/** 问答一条条配成对：没答出来的那一问也留着，显示原因 */
function toTurns(rows: AssistantMessage[]): ChatTurn[] {
  const turns: ChatTurn[] = []
  for (const row of rows) {
    if (row.role === 'user') {
      turns.push({ id: ++seq, question: row.content, draft: '', answer: null, tools: [], error: '这句没答完', state: 'failed', startedAt: 0, thinking: false })
      continue
    }
    const turn = turns.at(-1)
    if (!turn || turn.state !== 'failed' || turn.answer !== null) continue
    if (row.error === null && row.content) {
      turn.answer = row.content
      turn.error = null
      turn.state = 'done'
    } else if (row.error === '用户中途停止') {
      turn.error = null
      turn.state = 'stopped'
    } else {
      turn.error = row.error ?? '这句没答完'
    }
  }
  return turns
}

async function openConversation(id: string) {
  if (state.busy) return
  const gen = generation
  const view = ++viewSeq
  const latest = () => gen === generation && view === viewSeq && !state.busy
  state.openError = ''
  openingId = id
  try {
    const rows = await withToken(gen, (tok) => assistantApi.messages(tok, id))
    if (!latest() || sessionChanged()) return
    state.turns = toTurns(rows)
    state.conversationId = id
  } catch (e) {
    if (latest() && !(e instanceof Stale) && !sessionChanged()) state.openError = messageOf(e, '这个对话没打开')
  } finally {
    if (view === viewSeq) openingId = null
  }
}

/**
 * 删掉自己的一个对话（找不回来，调用方先确认）。删的是卡片里正开着的，卡片清空成新对话。
 * 成功返回 true；没删成抛 AssistantError（消息能直接给人看）
 */
async function deleteConversation(id: string): Promise<boolean> {
  const gen = generation
  try {
    await withToken(gen, (tok) => assistantApi.deleteConversation(tok, id))
  } catch (e) {
    // 删的途中退出、换了人：不报给现在这个人（报出来是上一个人的事，或者是请求被中止的英文 canceled）
    if (gen !== generation || e instanceof Stale) return false
    throw e
  }
  if (gen !== generation || sessionChanged()) return false
  deleted.add(id)
  state.history = state.history.filter((c) => c.id !== id)
  // 正在打开的就是它：作废那次打开，迟到的结果不再把删掉的对话显示出来
  if (openingId === id) {
    viewSeq++
    openingId = null
  }
  if (state.conversationId === id && !state.busy) {
    viewSeq++
    state.turns = []
    state.conversationId = null
    state.openError = ''
  }
  return true
}

export function useAssistant() {
  wire()
  const user = useUserStore()
  const enabled = computed(() => user.info?.features?.ai === true && user.hasPerm(ASSISTANT_PERM))
  /** 查过、确实用不了（没启动、没配模型）：图标变灰、提示"暂时用不了"，卡片里不让发 */
  const unavailable = computed(() => state.status === 'down' || state.status === 'noModel')

  function show() {
    state.open = true
    void checkHealth()
  }
  function hide() {
    state.open = false
  }
  function toggle() {
    if (state.open) hide()
    else show()
  }

  return { state, enabled, unavailable, show, hide, toggle, ask, stop, newChat, checkHealth, loadHistory, openConversation, deleteConversation }
}
