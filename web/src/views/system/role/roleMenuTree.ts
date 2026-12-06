import type { MenuNode, Role } from '@/types/system'

/**
 * 角色管理权限树纯逻辑（补"查看"叶子、叶子勾选集合计算、搜索过滤、从别的角色复制勾选集合）：
 * 不依赖 Vue / Element Plus，供单测直接运行。
 */

/**
 * 页面自己带"看"的权限码（basic:basics:list），按钮带其余的（V4、V16）。树里勾一个有下级的节点等于勾它全部下级，
 * 所以"只能看、不能改"勾不出来：只授了页面、没授按钮的角色（如 V16 的业务看"基础"），打开时页面显示成没勾，
 * 一保存就把它丢了。给这种页面在按钮前面加一个"查看"叶子代表页面自己，id 是 `view:页面 id`：
 * 打开时页面授了就勾它，保存时换回页面的 id。勾了别的按钮，页面是半选，照样存进去，所以能改的一定能看。
 * 停用的菜单（如成品，RFC 024 §6）分了也不出，名字后面标"已停用"。
 */
export function withViewLeaf(nodes: readonly MenuNode[]): MenuNode[] {
  return nodes.map((raw) => {
    const children = withViewLeaf(raw.children)
    const node = raw.status === 0 ? { ...raw, name: `${raw.name}（已停用）` } : raw
    if (node.type !== 2 || !node.perms || children.length === 0) return { ...node, children }
    const view: MenuNode = { ...node, id: `view:${node.id}`, parentId: node.id, name: '查看', type: 3, sort: -1, children: [] }
    return { ...node, children: [view, ...children] }
  })
}

/** 只把叶子设为勾选，上级勾选态由树自动汇总 */
export function leafIds(nodes: readonly MenuNode[], wanted: ReadonlySet<string>): string[] {
  return nodes.flatMap((node) =>
    node.children.length > 0 ? leafIds(node.children, wanted) : wanted.has(node.id.replace(/^view:/, '')) ? [node.id] : [],
  )
}

export function allLeafIds(nodes: readonly MenuNode[]): string[] {
  return nodes.flatMap((n) => (n.children.length ? allLeafIds(n.children) : [n.id]))
}

/** 权限树搜索：按名称或权限码大小写不敏感匹配 */
export function matchesMenuNode(node: Pick<MenuNode, 'name' | 'perms'>, keyword: string): boolean {
  const kw = keyword.trim().toLowerCase()
  if (!kw) return true
  if (node.name.toLowerCase().includes(kw)) return true
  return Boolean(node.perms && node.perms.toLowerCase().includes(kw))
}

/** 从别的角色复制权限时，算出当前权限树应勾选的叶子 key 集合（不自动保存） */
export function resolveCopiedMenuLeafKeys(
  tree: readonly MenuNode[],
  source: Pick<Role, 'allBusiness'>,
  sourceMenuIds: readonly string[],
): string[] {
  return source.allBusiness ? allLeafIds(tree) : leafIds(tree, new Set(sourceMenuIds))
}
