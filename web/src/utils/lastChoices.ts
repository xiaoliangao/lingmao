import { toValue, type MaybeRefOrGetter } from 'vue'
import { loadDict } from '@/composables/useDict'
import { useUserStore } from '@/stores/user'
import { readStorage, writeStorage } from './safeStorage'

/**
 * 新建时沿用上次（RFC 025 §2）：每人每种表单记下上次新建保存成功时选的几项（品牌、季节、仓库……），
 * 下次干净的新建预填。记在浏览器本机，按账号分，不加接口。
 *
 *   const last = useLastChoices('sample')                    // 按单据类型分的传 getter：() => `inv-doc:${type}`
 *   // 干净的新建，选项取回来以后、markSaved() 之前（复制、转款、带值进来的不调）：
 *   await last.restore(form, { brand: dictHas('brand'), sizeGroupId: inList(() => groups.value.map((g) => g.id)) })
 *   // 新建保存成功以后：
 *   last.save(form, ['brand', 'sizeGroupId'])
 *
 * restore 每项给一个核对：上次的值还在选项里（启用的字典值、还在的仓库）才填，不在的留默认；空的不填
 */
type Check = (value: unknown) => boolean | Promise<boolean>

export function useLastChoices(form: MaybeRefOrGetter<string>) {
  const user = useUserStore()
  const key = () => `lingmao-last:${location.host}:${user.info?.id ?? 'anonymous'}:${toValue(form)}`

  function read(): Record<string, unknown> {
    try {
      const value: unknown = JSON.parse(readStorage(key()) ?? 'null')
      return value && typeof value === 'object' && !Array.isArray(value) ? (value as Record<string, unknown>) : {}
    } catch {
      return {}
    }
  }

  async function restore<T extends object>(target: T, checks: { [K in keyof T]?: Check }): Promise<void> {
    const last = read()
    for (const [field, check] of Object.entries(checks) as [string, Check][]) {
      const value = last[field]
      if (value === undefined || value === null || value === '') continue
      try {
        if (await check(value)) (target as Record<string, unknown>)[field] = value
      } catch {
        // 选项取不回来：不预填，照常新建
      }
    }
  }

  function save<T extends object, K extends keyof T>(source: T, fields: K[]) {
    writeStorage(key(), JSON.stringify(Object.fromEntries(fields.map((field) => [field, source[field] ?? null]))))
  }

  return { restore, save }
}

/** 字典里还启用着的值 */
export const dictHas = (type: string): Check => async (value) =>
  typeof value === 'string' && (await loadDict(type)).some((o) => o.value === value && o.status === 1)

/** 在这些 id（或别的值）里 */
export const inList = (values: () => readonly unknown[]): Check => (value) => values().includes(value)

/** 树里有这个节点（品类、物料分类）；leafOnly 只认没有下级的 */
export function inTree(nodes: () => readonly { id: string; children?: unknown[] | null }[], leafOnly = false): Check {
  const has = (list: readonly { id: string; children?: unknown[] | null }[], value: unknown): boolean =>
    list.some((n) => {
      const children = (n.children ?? []) as { id: string; children?: unknown[] | null }[]
      return (n.id === value && (!leafOnly || !children.length)) || has(children, value)
    })
  return (value) => has(nodes(), value)
}
