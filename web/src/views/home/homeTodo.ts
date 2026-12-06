import type { TodoGroup, TodoGroupKey } from '@/types/home'

/**
 * 首页待办分组展示与「还有 N 条」计算纯逻辑（不依赖 Vue / Element Plus）。
 */

/** 只有一组待办时直接展开该组；多组且选「全部」时返回 null（走每组预览） */
export function resolveExpandedTodoGroup(
  groups: readonly TodoGroup[],
  activeKey: 'ALL' | TodoGroupKey,
): TodoGroup | null {
  if (groups.length === 1) return groups[0] ?? null
  if (activeKey === 'ALL') return null
  return groups.find((g) => g.key === activeKey) ?? null
}

/** 超过已展示条数且该组有对应列表入口时，返回「还有 N 条」与跳转地址 */
export function computeTodoMore(
  group: Pick<TodoGroup, 'key' | 'total' | 'items'>,
  moreMap: Record<TodoGroupKey, string | null>,
): { count: number; to: string } | null {
  const count = group.total - group.items.length
  const to = moreMap[group.key]
  if (count <= 0 || !to) return null
  return { count, to }
}
