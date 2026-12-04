import { useTabsStore } from '@/stores/tabs'

/**
 * "新建"按钮要去的地址（RFC 023 §2：新建在页签里开，能并排开几个，各自留着填了一半的内容）。
 * base 没开着就是 base，开着就挑第一个没开着的 base/2、base/3……（路由在 router/index.ts 的 DETAIL_ROUTES 里挂了 /new/:n）
 *
 *   router.push(nextNewPath('/samples/new'))
 */
export function nextNewPath(base: string): string {
  const tabs = useTabsStore()
  if (!tabs.has(base)) return base
  for (let n = 2; ; n++) {
    const path = `${base}/${n}`
    if (!tabs.has(path)) return path
  }
}
