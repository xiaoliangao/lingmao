import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useTabsStore } from '@/stores/tabs'

/**
 * 审下一张（RFC 025 §3）：详情页审核、驳回成功以后，按首页"待我审核"一样的条件问一次列表，
 * 取第一张能审（行上 actions 有 audit）、又不是这一张的；页头放「审下一张」，点了在当前页签打开（关掉这张）。
 *
 *   const nextAudit = useNextAudit(() => purchaseApi.page({ page: 1, size: 20, status: ['PENDING'], auditForMe: true }))
 *   async function act(action) { const ok = await runDocAction(…); if (ok) { await refresh(); if (action === 'audit' || action === 'reject') void nextAudit.find() } }
 *   <el-button v-if="nextAudit.next.value" type="primary" @click="nextAudit.open()">{{ nextAudit.label.value }}</el-button>
 *
 * 详情地址照这一页的换掉末尾的 id（/purchases/12 → /purchases/13；/stock-in/5 → /stock-in/6）
 */
interface AuditRow {
  id: string
  no: string
  actions: readonly string[]
}

export function useNextAudit(fetch: () => Promise<{ list: AuditRow[]; total: number }>) {
  const route = useRoute()
  const router = useRouter()
  const tabs = useTabsStore()
  const path = route.path
  const currentId = String(route.params.id ?? '')
  const next = ref<{ id: string; no: string; left: number } | null>(null)
  const label = ref('')

  /** 找下一张；没有了提示一句 */
  async function find() {
    next.value = null
    try {
      const page = await fetch()
      const hit = page.list.find((row) => row.id !== currentId && row.actions.includes('audit'))
      if (!hit) {
        ElMessage({ type: 'success', message: '待你审核的都处理完了', grouping: true })
        return
      }
      const left = page.total - (page.list.some((row) => row.id === currentId) ? 1 : 0)
      next.value = { id: hit.id, no: hit.no, left }
      label.value = left > 1 ? `审下一张 ${hit.no}（还有 ${left} 张）` : `审下一张 ${hit.no}`
    } catch {
      // 只是方便，查不到就不出按钮
    }
  }

  async function open() {
    if (!next.value) return
    const to = path.replace(/\/\d+$/, `/${next.value.id}`)
    await router.push(to)
    tabs.close(path, to)
  }

  return { next, label, find, open }
}
