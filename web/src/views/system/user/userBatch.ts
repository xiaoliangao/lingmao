import type { Dept, User } from '@/types/system'

/** 用户管理批量加/去角色、设部门、建档赋权失败提示纯逻辑 */

export function sameIdSet(a: readonly string[], b: readonly string[]): boolean {
  const setA = new Set(a)
  const setB = new Set(b)
  if (setA.size !== setB.size) return false
  for (const id of setA) {
    if (!setB.has(id)) return false
  }
  return true
}

export function mergeRoleIds(existing: readonly string[], toAdd: readonly string[]): string[] {
  const out = [...existing]
  const seen = new Set(existing)
  for (const id of toAdd) {
    if (!seen.has(id)) {
      seen.add(id)
      out.push(id)
    }
  }
  return out
}

export function excludeRoleIds(existing: readonly string[], toRemove: readonly string[]): string[] {
  const drop = new Set(toRemove)
  return existing.filter((id) => !drop.has(id))
}

export function canBatchAddRoles(user: Pick<User, 'partnerId' | 'roles'>, toAdd: readonly string[]): boolean {
  if (user.partnerId || !toAdd.length) return false
  const owned = new Set(user.roles.map((r) => r.id))
  return toAdd.some((id) => !owned.has(id))
}

export function canBatchRemoveRoles(user: Pick<User, 'partnerId' | 'roles'>, toRemove: readonly string[]): boolean {
  if (user.partnerId || !toRemove.length) return false
  const owned = new Set(user.roles.map((r) => r.id))
  return toRemove.some((id) => owned.has(id))
}

export function canBatchSetDepts(user: Pick<User, 'partnerId' | 'depts'>, nextDeptIds: readonly string[]): boolean {
  if (user.partnerId) return false
  return !sameIdSet(user.depts.map((d) => d.id), nextDeptIds)
}

export function collectDeptNames(tree: readonly Dept[], ids: readonly string[]): string[] {
  const map = new Map<string, string>()
  const walk = (nodes: readonly Dept[]) => {
    for (const n of nodes) {
      map.set(n.id, n.name)
      if (n.children?.length) walk(n.children)
    }
  }
  walk(tree)
  return ids.map((id) => map.get(id) ?? id)
}

export function formatCreateRoleAssignFailMessage(errorMessage?: string | null): string {
  const msg = errorMessage?.trim()
  return msg
    ? `人建好了，角色没分上，去「分配角色」再分（${msg}）`
    : '人建好了，角色没分上，去「分配角色」再分'
}
