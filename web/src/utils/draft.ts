import { readStorage, writeStorage } from './safeStorage.ts'
export const DRAFT_PREFIX = 'lingmao-draft:'
export const DRAFT_TTL = 24 * 60 * 60 * 1000
export const DRAFT_LIMIT = 512 * 1024
export interface Draft { at: number; baseline: string; data: unknown; identity?: string }
// 带密钥的表单不存草稿（管理后台填的钉钉 clientSecret、AI 功能模型服务的 apiKey）
const secretKey = /password|token|secret|apiKey|bank|accountNo|accountNumber/i
export function containsSecrets(value: unknown): boolean {
  if (!value || typeof value !== 'object') return false
  return Object.entries(value).some(([key, entry]) => secretKey.test(key) || containsSecrets(entry))
}
export function readDraft(key: string, now = Date.now()): Draft | null {
  const raw = readStorage(key)
  if (!raw) return null
  try {
    if (raw.length > DRAFT_LIMIT) throw new Error('size')
    const value: unknown = JSON.parse(raw)
    if (!value || typeof value !== 'object' || !('at' in value) || !('baseline' in value) || !('data' in value) || typeof value.at !== 'number' || typeof value.baseline !== 'string' || now - value.at > DRAFT_TTL || value.at > now || containsSecrets(value.data)) throw new Error('shape')
    const identity = 'identity' in value ? value.identity : undefined
    if (identity !== undefined && typeof identity !== 'string') throw new Error('identity')
    return identity === undefined
      ? { at: value.at, baseline: value.baseline, data: value.data }
      : { at: value.at, baseline: value.baseline, data: value.data, identity }
  } catch { writeStorage(key, null); return null }
}
export function saveDraft(key: string, baseline: string, data: unknown, identity?: string): boolean {
  if (containsSecrets(data)) return false
  try {
    const payload: Draft = identity === undefined ? { at: Date.now(), baseline, data } : { at: Date.now(), baseline, data, identity }
    const raw = JSON.stringify(payload)
    return raw.length <= DRAFT_LIMIT && writeStorage(key, raw)
  } catch { return false }
}
/** 拼出带身份的草稿键：用 encodeURIComponent 避免冒号等字符碰撞，并与旧版无身份键区分。 */
export function scopedDraftKey(baseKey: string, identity: string): string {
  return `${baseKey}:id=${encodeURIComponent(identity)}`
}
/** 清理 localStorage 中已过期或损坏的草稿，避免历史带身份草稿或旧草稿长期占满配额。 */
export function pruneExpiredDrafts(now = Date.now(), prefix = DRAFT_PREFIX): number {
  try {
    const keys: string[] = []
    for (let i = 0; i < localStorage.length; i++) {
      const key = localStorage.key(i)
      if (key && key.startsWith(prefix)) keys.push(key)
    }
    let removed = 0
    for (const key of keys) {
      if (readDraft(key, now) === null) removed++
    }
    return removed
  } catch { return 0 }
}
/** 就地修改已有的响应式对象（含嵌套数组），不替换 getter 返回的外壳。 */
const mapFields = new Set(['qtys', 'defects', 'remarks', 'sizeUsages', 'sizePrices', 'skuMap'])
function safeValue(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(safeValue)
  if (!value || typeof value !== 'object') return value
  return Object.fromEntries(Object.entries(value).filter(([key]) => !['__proto__', 'constructor', 'prototype'].includes(key)).map(([key, entry]) => [key, safeValue(entry)]))
}
export function restoreDraftValue(target: unknown, value: unknown, field?: string): void {
  if (Array.isArray(target) && Array.isArray(value)) { target.splice(0, target.length, ...value.map(safeValue)); return }
  if (!target || typeof target !== 'object' || !value || typeof value !== 'object' || Array.isArray(value)) return
  const current = target as Record<string, unknown>
  for (const [key, entry] of Object.entries(value)) {
    if (['__proto__', 'constructor', 'prototype'].includes(key)) continue
    if (!(key in current) && !mapFields.has(field ?? '') && !/^\d{1,19}$/.test(key)) continue
    if (current[key] && typeof current[key] === 'object' && entry && typeof entry === 'object') restoreDraftValue(current[key], entry, key)
    else current[key] = safeValue(entry)
  }
}
