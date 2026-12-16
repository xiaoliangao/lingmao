import { getCurrentInstance, computed, onBeforeUnmount, onMounted, ref, toValue, watch, type MaybeRefOrGetter, type Ref } from 'vue'
import { onBeforeRouteLeave, useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useTabsStore } from '@/stores/tabs'
import { provideUploadScope } from './usePendingUploads'
import { useUserStore } from '@/stores/user'
import { DRAFT_PREFIX, pruneExpiredDrafts, readDraft, restoreDraftValue, saveDraft, scopedDraftKey, type Draft } from '@/utils/draft'
import { writeStorage } from '@/utils/safeStorage'
import { sessionChanged } from '@/utils/token'
import { trackUnsavedForm } from '@/utils/uiHealth'

/**
 * 表单有没保存的修改时，丢掉之前问一声（"有没保存的修改，……以后就没了"，点"继续编辑"就留着）：
 * - 首页这一侧开着页签的页面：切到别的页签不问（页面还在，切回来接着填）；
 *   关这个页签、去管理后台、退出登录时问（TabsBar、AppLayout、侧边栏会查这里登记的修改）
 * - 管理后台、没开页签的页面：点菜单、浏览器后退离开这一页时问
 * - 关浏览器标签、刷新：浏览器自己的"离开此网站？"
 * - 对话框里的表单：点 ×、按 Esc、点遮罩关对话框时问；点"取消"按钮是明确不要了，不问
 *
 * 对话框里的表单——打开对话框那一刻记下表单的样子，之后改了就算有修改，关掉就不算了：
 *   const guard = useUnsavedChanges(form, dialogVisible)
 *   <el-dialog v-model="dialogVisible" :before-close="guard.beforeClose">
 *   （先给表单填好值，再 dialogVisible = true；保存成功后照常 dialogVisible = false）
 *
 * 整页的表单（详情页、新建页）——加载完、保存完调 markSaved()：
 *   const guard = useUnsavedChanges(form)
 *   onMounted(async () => { Object.assign(form, await orderApi.get(id)); guard.markSaved() })
 *   async function save() { await orderApi.update(id, form); guard.markSaved() }
 *
 * source 可以是 reactive 对象、ref（如勾选的 id 数组）或 getter；按 JSON 比较，表单里放普通的值就行
 */
export interface UnsavedChangesOptions {
  restore?: (value: unknown) => void | Promise<void>
  ready?: () => boolean
  /**
   * 同一组件实例会给不同记录/动作打开时（如源单生成单据、报工/回货、批量设值），返回当前目标身份；
   * 身份未就绪时返回 null（期间不读、不写草稿）。传入后草稿键与草稿体都带身份并在恢复前核对，
   * 每次打开重置提示/写入状态，旧版无身份草稿不再恢复并会被清掉。
   */
  identity?: () => string | null | undefined
}

const PRUNE_INTERVAL = 5 * 60 * 1000
let lastPruneAt = 0

function maybePruneExpiredDrafts() {
  const now = Date.now()
  if (now - lastPruneAt < PRUNE_INTERVAL) return
  lastPruneAt = now
  pruneExpiredDrafts(now)
}

export function useUnsavedChanges(source: MaybeRefOrGetter<unknown>, active?: Ref<boolean>, options: UnsavedChangesOptions = {}) {
  const uploads = provideUploadScope()
  const serialize = () => JSON.stringify(toValue(source) ?? null)
  const snapshot = ref(serialize())
  const route = useRoute()
  // 在 setup 时固定地址：keep-alive 切到别的页签时 route.path 会变，草稿归属不能跟着漂。
  const routePath = route.path
  const instance = getCurrentInstance()
  const component = (instance?.type as { __name?: string } | undefined)?.__name ?? 'form'
  // 同一个组件里有几个守卫时分开记，重新加载后键不变。
  const owner = instance as (typeof instance & { draftCount?: number }) | null
  const index = owner ? (owner.draftCount = (owner.draftCount ?? 0) + 1) : 1
  const userStore = useUserStore()
  const hasIdentity = typeof options.identity === 'function'
  const baseDraftKey = () => `${DRAFT_PREFIX}${location.host}:${userStore.info?.id ?? 'anonymous'}:${routePath}:${component}:${index}`
  const initialBaseKey = baseDraftKey()
  let currentIdentity: string | null = null
  let currentDraftKey: string | null = hasIdentity ? null : initialBaseKey
  let previousDraft: Draft | null = hasIdentity ? null : readDraft(initialBaseKey)
  let offered = false
  let writtenHere = false
  let openSeq = 0
  let draftTimer: ReturnType<typeof setTimeout> | undefined

  function resolveIdentity(): string | null {
    if (!options.identity) return null
    const value = options.identity()
    return typeof value === 'string' && value.length > 0 ? value : null
  }
  function dropLegacyUnscopedDraft() {
    if (!hasIdentity) return
    writeStorage(baseDraftKey(), null)
  }
  function readMatchedDraft(key: string, expectedIdentity: string): Draft | null {
    const found = readDraft(key)
    if (!found) return null
    // 内容一致不能替代身份；缺少身份或身份不符时视为无效并清掉。
    if (found.identity !== expectedIdentity) {
      writeStorage(key, null)
      return null
    }
    return found
  }
  function syncDraftScope(forceReload = false) {
    if (!hasIdentity) return
    const nextIdentity = resolveIdentity()
    const nextKey = nextIdentity === null ? null : scopedDraftKey(baseDraftKey(), nextIdentity)
    if (!forceReload && nextIdentity === currentIdentity && nextKey === currentDraftKey) return
    clearTimeout(draftTimer)
    currentIdentity = nextIdentity
    currentDraftKey = nextKey
    offered = false
    writtenHere = false
    previousDraft = nextKey && nextIdentity !== null ? readMatchedDraft(nextKey, nextIdentity) : null
  }
  if (hasIdentity) {
    dropLegacyUnscopedDraft()
    maybePruneExpiredDrafts()
  }

  async function offerDraft(loaded = false) {
    if ((active && !active.value) || (options.ready && !options.ready())) return
    if (hasIdentity) {
      syncDraftScope()
      if (currentIdentity === null || !currentDraftKey) return
    }
    const candidate = previousDraft
    const expectedKey = currentDraftKey
    const expectedIdentity = currentIdentity
    const expectedSeq = openSeq
    if (offered || !candidate || !expectedKey) return
    if (hasIdentity && candidate.identity !== expectedIdentity) {
      writeStorage(expectedKey, null)
      previousDraft = null
      return
    }
    const current = serialize()
    if (current !== candidate.baseline) {
      if (loaded) { offered = true; ElMessage.warning('服务器内容已变化，旧草稿已保留，请核对后再编辑') }
      return
    }
    offered = true
    try {
      await ElMessageBox.confirm('找到这份表单未保存的草稿，是否恢复？', '恢复草稿', { confirmButtonText: '恢复草稿', cancelButtonText: '放弃草稿', distinguishCancelAndClose: true })
      if ((active && !active.value) || sessionChanged() || openSeq !== expectedSeq) return
      if (hasIdentity && (resolveIdentity() !== expectedIdentity || currentDraftKey !== expectedKey)) return
      if (serialize() !== candidate.baseline) return
      if (options.restore) await options.restore(candidate.data)
      else restoreDraftValue(toValue(source), candidate.data)
      if (openSeq === expectedSeq) writtenHere = true
    } catch (reason) { if (reason === 'cancel') writeStorage(expectedKey, null) }
  }
  function persistDraft() {
    if (!dirty.value || sessionChanged()) return
    if (hasIdentity) {
      if (options.ready && !options.ready()) return
      const nextIdentity = resolveIdentity()
      // 身份未就绪或与当前快照归属不一致时不落盘，避免把旧表单写到新身份下。
      if (nextIdentity === null || nextIdentity !== currentIdentity || !currentDraftKey) return
      writtenHere = saveDraft(currentDraftKey, snapshot.value, toValue(source), currentIdentity) || writtenHere
      return
    }
    if (!currentDraftKey) return
    writtenHere = saveDraft(currentDraftKey, snapshot.value, toValue(source)) || writtenHere
  }
  watch(serialize, () => { clearTimeout(draftTimer); draftTimer = setTimeout(persistDraft, 750) })
  // 延迟到挂载后再首次读取 identity，避免调用方在 setup 里把依赖的 computed 写在 useUnsavedChanges 下方触发 TDZ。
  onMounted(() => {
    if (hasIdentity && (!active || active.value) && currentDraftKey === null) syncDraftScope(true)
    void offerDraft()
  })
  if (options.ready) watch(options.ready, (ready) => { if (ready) void offerDraft(true) })
  onBeforeUnmount(() => { clearTimeout(draftTimer); persistDraft() })

  /** 有没保存的修改 */
  const dirty = computed(() => (active ? active.value : true) && (serialize() !== snapshot.value || uploads.pending.value > 0))
  onBeforeUnmount(trackUnsavedForm(() => dirty.value))

  function discardDraft() {
    clearTimeout(draftTimer)
    snapshot.value = serialize()
    if (currentDraftKey) writeStorage(currentDraftKey, null)
    previousDraft = null
    writtenHere = false
    offered = true
  }

  /** 记下现在的样子：之后再改才算有修改 */
  function markSaved(loaded = true) {
    snapshot.value = serialize()
    clearTimeout(draftTimer)
    if (hasIdentity) syncDraftScope()
    if (writtenHere) {
      if (currentDraftKey) writeStorage(currentDraftKey, null)
      previousDraft = null
      writtenHere = false
    } else void offerDraft(loaded)
  }

  const confirmDiscard = (message: string, title: string, confirmText: string) =>
    ElMessageBox.confirm(message, title, {
      confirmButtonText: confirmText,
      cancelButtonText: '继续编辑',
      confirmButtonClass: 'el-button--danger',
    })

  // 对话框打开的那一刻记一次（sync：赋值 dialogVisible = true 时马上记，这时表单已经填好了）
  if (active) {
    watch(
      active,
      (on) => {
        openSeq++
        if (on) {
          if (hasIdentity) {
            dropLegacyUnscopedDraft()
            maybePruneExpiredDrafts()
            syncDraftScope(true)
          }
          markSaved(false)
        } else {
          discardDraft()
          if (hasIdentity) {
            currentIdentity = null
            currentDraftKey = null
          }
          uploads.discard()
        }
      },
      { flush: 'sync' },
    )
  }

  /** el-dialog 的 before-close：有修改先问，确定不要了才关 */
  function beforeClose(done: () => void) {
    if (!dirty.value) {
      done()
      return
    }
    confirmDiscard('有没保存的修改，关掉以后就没了（包括正在上传的文件）。', '关掉对话框', '不保存，关掉').then(() => { discardDraft(); uploads.discard(); done() }, () => {})
  }

  // 整页的表单：按这一页的地址登记到页签里，关页签、离开首页这一侧时由那边来问
  // （对话框是盖住整页的，开着的时候点不到页签，不用登记）
  const tabs = useTabsStore()
  const path = useRoute().path
  if (!active) {
    const untrack = tabs.trackDirty(path, () => dirty.value, discardDraft)
    onBeforeUnmount(untrack)
  }

  onBeforeRouteLeave(async () => {
    if (!dirty.value) return true
    if (!active) {
      // 开着页签：切走以后页面还在，不问
      if (tabs.has(path)) return true
      // 页签刚关掉：关的时候已经问过了
      if (!tabs.isDirty(path)) return true
    }
    try {
      await confirmDiscard('有没保存的修改，离开以后就没了。', '离开这一页', '不保存，离开')
      discardDraft()
      uploads.discard()
      return true
    } catch {
      return false
    }
  })

  // 关标签、刷新：浏览器只认 preventDefault，提示的字由浏览器自己定。
  // 页签里切走的页面（keep-alive）还挂着这个监听，里面没保存的照样会拦
  function onBeforeUnload(event: BeforeUnloadEvent) {
    if (!dirty.value) return
    persistDraft()
    event.preventDefault()
    event.returnValue = ''
  }

  onMounted(() => window.addEventListener('beforeunload', onBeforeUnload))
  onBeforeUnmount(() => window.removeEventListener('beforeunload', onBeforeUnload))

  async function waitForUploads() {
    const ok = await uploads.wait()
    if (!ok) ElMessage.warning('有文件未完成上传，本次未保存。请重试上传后再保存')
    return ok
  }
  return { dirty, markSaved, beforeClose, discardDraft, pendingUploads: uploads.pending, waitForUploads, discardUploads: uploads.discard }
}
