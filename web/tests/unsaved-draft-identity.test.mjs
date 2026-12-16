import assert from 'node:assert/strict'
import { existsSync } from 'node:fs'
import { registerHooks } from 'node:module'
import { dirname, resolve } from 'node:path'
import test from 'node:test'
import { fileURLToPath, pathToFileURL } from 'node:url'
import { computed, createRenderer, defineComponent, nextTick, reactive, ref } from 'vue'
import { sourceActionBucketKey } from '../src/components/doc/invFill.ts'

class MemoryStorage {
  #map = new Map()
  get length() { return this.#map.size }
  key(index) { return [...this.#map.keys()][index] ?? null }
  getItem(key) { return this.#map.has(String(key)) ? this.#map.get(String(key)) : null }
  setItem(key, value) { this.#map.set(String(key), String(value)) }
  removeItem(key) { this.#map.delete(String(key)) }
  clear() { this.#map.clear() }
  keys() { return [...this.#map.keys()] }
}

const storage = new MemoryStorage()
const session = new MemoryStorage()
const windowListeners = new Map()

globalThis.localStorage = storage
globalThis.sessionStorage = session
globalThis.location = { host: 'localhost:5173' }
globalThis.window = {
  addEventListener(type, fn) {
    if (!windowListeners.has(type)) windowListeners.set(type, new Set())
    windowListeners.get(type).add(fn)
  },
  removeEventListener(type, fn) {
    windowListeners.get(type)?.delete(fn)
  },
  dispatch(type, event) {
    for (const fn of [...(windowListeners.get(type) ?? [])]) fn(event)
  },
}

const env = {
  route: reactive({ path: '/stock-out' }),
  userId: 'u1',
  sessionChanged: false,
  confirmCalls: [],
  warnings: [],
  confirmHandler: async () => 'confirm',
  reset() {
    storage.clear()
    session.clear()
    windowListeners.clear()
    this.route.path = '/stock-out'
    this.userId = 'u1'
    this.sessionChanged = false
    this.confirmCalls = []
    this.warnings = []
    this.confirmHandler = async () => 'confirm'
  },
}
globalThis.__unsavedDraftTestEnv = env

const MOCKS = {
  'vue-router': `
    export const useRoute = () => globalThis.__unsavedDraftTestEnv.route
    export const onBeforeRouteLeave = () => {}
  `,
  'element-plus': `
    export const ElMessage = {
      warning: (msg) => { globalThis.__unsavedDraftTestEnv.warnings.push(msg) },
      info: () => {},
      success: () => {},
    }
    export const ElMessageBox = {
      confirm: (message, title, opts) => {
        const entry = { message, title, opts }
        globalThis.__unsavedDraftTestEnv.confirmCalls.push(entry)
        return globalThis.__unsavedDraftTestEnv.confirmHandler(entry)
      },
    }
  `,
  '@/stores/tabs': `
    export const useTabsStore = () => ({
      trackDirty: () => () => {},
      has: () => false,
      isDirty: () => false,
    })
  `,
  '@/stores/user': `
    export const useUserStore = () => ({
      get info() { return globalThis.__unsavedDraftTestEnv.userId ? { id: globalThis.__unsavedDraftTestEnv.userId } : null },
    })
  `,
  '@/utils/token': `
    export const sessionChanged = () => globalThis.__unsavedDraftTestEnv.sessionChanged
  `,
  '@/utils/uiHealth': `
    export const trackUnsavedForm = () => () => {}
  `,
  './usePendingUploads': `
    import { ref } from 'vue'
    export const provideUploadScope = () => ({
      pending: ref(0),
      discard: () => {},
      wait: async () => true,
    })
  `,
}

const srcDir = fileURLToPath(new URL('../src', import.meta.url))
registerHooks({
  resolve(specifier, context, nextResolve) {
    if (Object.hasOwn(MOCKS, specifier)) {
      return { url: `test-mock:///${encodeURIComponent(specifier)}`, format: 'module', shortCircuit: true }
    }
    if (specifier.startsWith('@/')) {
      const base = resolve(srcDir, specifier.slice(2))
      const file = existsSync(base) ? base : `${base}.ts`
      if (existsSync(file)) return { url: pathToFileURL(file).href, format: 'module-typescript', shortCircuit: true }
    }
    if (specifier.startsWith('.') && context.parentURL?.startsWith('file://')) {
      const base = resolve(dirname(fileURLToPath(context.parentURL)), specifier)
      if (!existsSync(base) && existsSync(`${base}.ts`)) {
        return { url: pathToFileURL(`${base}.ts`).href, format: 'module-typescript', shortCircuit: true }
      }
    }
    if (context.parentURL?.startsWith('test-mock:///')) {
      return nextResolve(specifier, { ...context, parentURL: import.meta.url })
    }
    return nextResolve(specifier, context)
  },
  load(url, context, nextLoad) {
    if (url.startsWith('test-mock:///')) {
      const key = decodeURIComponent(url.slice('test-mock:///'.length))
      return { format: 'module', source: MOCKS[key], shortCircuit: true }
    }
    return nextLoad(url, context)
  },
})

const { useUnsavedChanges } = await import('../src/composables/useUnsavedChanges.ts')
const { DRAFT_PREFIX, DRAFT_TTL, pruneExpiredDrafts, readDraft, saveDraft, scopedDraftKey } = await import('../src/utils/draft.ts')

const noop = () => {}
const renderer = createRenderer({
  patchProp: noop,
  insert: noop,
  remove: noop,
  createElement: () => ({}),
  createText: () => ({}),
  createComment: () => ({}),
  setText: noop,
  setElementText: noop,
  parentNode: () => null,
  nextSibling: () => null,
})

function mountComposable(name, setupFn) {
  let exposed
  const Comp = defineComponent({
    setup() {
      exposed = setupFn()
      return () => null
    },
  })
  Comp.__name = name
  const app = renderer.createApp(Comp)
  app.mount({})
  return { api: exposed, unmount: () => app.unmount() }
}

const flush = async () => {
  await nextTick()
  await Promise.resolve()
  await Promise.resolve()
}

function triggerBeforeUnload() {
  let prevented = false
  globalThis.window.dispatch('beforeunload', {
    preventDefault() { prevented = true },
    returnValue: undefined,
  })
  return prevented
}

/** 模拟 SourceInvDocDialog 的异步打开与身份就绪时序 */
function mountSourceDialog() {
  return mountComposable('SourceInvDocDialog', () => {
    const visible = ref(false)
    const props = reactive({
      sourceKind: 'PRODUCTION',
      sourceId: null,
      docType: 'ISSUE_OUT',
      itemIds: undefined,
    })
    const loading = ref(false)
    const draft = ref(null)
    const loadedActionKey = ref(null)
    const sourceCompanyId = ref(undefined)
    const form = reactive({
      docDate: '2026-12-16',
      fromWarehouseId: 'wh-1',
      rows: [],
      remark: '',
    })
    const actionKey = () => sourceActionBucketKey(props.sourceKind, props.sourceId, props.docType, props.itemIds)
    const guard = useUnsavedChanges(
      () => ({ docDate: form.docDate, fromWarehouseId: form.fromWarehouseId, remark: form.remark, rows: form.rows }),
      visible,
      {
        identity: () => (props.sourceId && sourceCompanyId.value && loadedActionKey.value === actionKey() ? `${sourceCompanyId.value}:${actionKey()}` : null),
        ready: () => !loading.value && !!draft.value && loadedActionKey.value === actionKey(),
      },
    )

    async function open({ sourceKind = 'PRODUCTION', sourceId, docType = 'ISSUE_OUT', itemIds, companyId = 'C1', qty = 5 }) {
      props.sourceKind = sourceKind
      props.sourceId = sourceId
      props.docType = docType
      props.itemIds = itemIds
      visible.value = true
      sourceCompanyId.value = undefined
      loadedActionKey.value = null
      loading.value = true
      const key = actionKey()
      await Promise.resolve()
      sourceCompanyId.value = companyId
      draft.value = { source: { id: sourceId }, companyId }
      loadedActionKey.value = key
      form.docDate = '2026-12-16'
      form.fromWarehouseId = 'wh-1'
      form.remark = ''
      form.rows = [{ materialSkuId: 'sku-1', sourceItemId: null, thisQty: qty }]
      guard.markSaved()
      loading.value = false
      await flush()
    }

    function close() {
      visible.value = false
      loadedActionKey.value = null
      sourceCompanyId.value = undefined
    }

    return { visible, props, form, guard, open, close }
  })
}

test('#14 A、B 初值相同时，B 不提示恢复 A 的草稿，C 对照不受影响，A 刷新后能恢复自己的草稿', async () => {
  env.reset()
  // 1. 打开生产单 A，默认数量 5 改为 4，触发刷新落盘（不关闭对话框）
  const first = mountSourceDialog()
  await first.api.open({ sourceId: 'PO-A', companyId: 'C1', qty: 5 })
  first.api.form.rows[0].thisQty = 4
  assert.equal(first.api.guard.dirty.value, true)
  assert.equal(triggerBeforeUnload(), true)
  first.unmount()

  // 确认草稿落盘在带身份的键下，且草稿体记录了身份
  const keys = storage.keys()
  assert.equal(keys.length, 1)
  assert.ok(keys[0].includes(':id='))
  const saved = readDraft(keys[0])
  assert.equal(saved?.identity, 'C1:PRODUCTION:PO-A:ISSUE_OUT:')

  // 2. 模拟刷新后重新挂载：先开初值完全一致的 B，不应提示恢复
  const second = mountSourceDialog()
  await second.api.open({ sourceId: 'PO-B', companyId: 'C1', qty: 5 })
  assert.equal(env.confirmCalls.length, 0)
  assert.equal(second.api.form.rows[0].thisQty, 5)
  second.api.close()
  await flush()

  // 关掉 B 不能把 A 的草稿删掉
  assert.equal(readDraft(keys[0])?.identity, 'C1:PRODUCTION:PO-A:ISSUE_OUT:')

  // 3. 对照 C（初值 6）也不提示恢复
  await second.api.open({ sourceId: 'PO-C', companyId: 'C1', qty: 6 })
  assert.equal(env.confirmCalls.length, 0)
  assert.equal(second.api.form.rows[0].thisQty, 6)
  second.api.close()
  await flush()

  // 4. 再开 A：应提示恢复，确认后 5 恢复成 4
  await second.api.open({ sourceId: 'PO-A', companyId: 'C1', qty: 5 })
  assert.equal(env.confirmCalls.length, 1)
  assert.equal(second.api.form.rows[0].thisQty, 4)

  // 5. 恢复后保存（markSaved）应清理草稿
  second.api.guard.markSaved()
  assert.equal(storage.getItem(keys[0]), null)
  second.unmount()
})

test('#14 换主体、换来源 id、换业务动作、换来源种类、换采购行组合、换用户都不串草稿', async () => {
  env.reset()
  const a = mountSourceDialog()
  await a.api.open({ sourceKind: 'PURCHASE', sourceId: '10', docType: 'PURCHASE_IN', itemIds: ['i2', 'i1'], companyId: 'C1', qty: 5 })
  a.api.form.rows[0].thisQty = 3
  triggerBeforeUnload()
  a.unmount()

  const variants = [
    { sourceKind: 'PURCHASE', sourceId: '10', docType: 'PURCHASE_IN', itemIds: ['i1', 'i2'], companyId: 'C2', qty: 5 }, // 换主体
    { sourceKind: 'PURCHASE', sourceId: '11', docType: 'PURCHASE_IN', itemIds: ['i1', 'i2'], companyId: 'C1', qty: 5 }, // 换来源 id
    { sourceKind: 'PURCHASE', sourceId: '10', docType: 'PURCHASE_RETURN', itemIds: ['i1', 'i2'], companyId: 'C1', qty: 5 }, // 换业务动作
    { sourceKind: 'PRODUCTION', sourceId: '10', docType: 'PURCHASE_IN', itemIds: ['i1', 'i2'], companyId: 'C1', qty: 5 }, // 换来源种类
    { sourceKind: 'PURCHASE', sourceId: '10', docType: 'PURCHASE_IN', itemIds: ['i1'], companyId: 'C1', qty: 5 }, // 换明细行集合
  ]
  const b = mountSourceDialog()
  for (const variant of variants) {
    await b.api.open(variant)
    assert.equal(env.confirmCalls.length, 0, `不应串到 ${JSON.stringify(variant)}`)
    assert.equal(b.api.form.rows[0].thisQty, 5)
    b.api.close()
  }

  // 换用户也不串
  env.userId = 'u2'
  await b.api.open({ sourceKind: 'PURCHASE', sourceId: '10', docType: 'PURCHASE_IN', itemIds: ['i1', 'i2'], companyId: 'C1', qty: 5 })
  assert.equal(env.confirmCalls.length, 0)
  b.api.close()

  // 切回原用户，itemIds 顺序不同但集合相同 -> 命中原草稿并恢复
  env.userId = 'u1'
  await b.api.open({ sourceKind: 'PURCHASE', sourceId: '10', docType: 'PURCHASE_IN', itemIds: ['i1', 'i2'], companyId: 'C1', qty: 5 })
  assert.equal(env.confirmCalls.length, 1)
  assert.equal(b.api.form.rows[0].thisQty, 3)
  b.unmount()
})

test('#14 关了对话框再开另一张，状态按每次打开重置且不串不丢', async () => {
  env.reset()
  // 先给 B 留一份未保存草稿
  const seed = mountSourceDialog()
  await seed.api.open({ sourceId: 'B', qty: 5 })
  seed.api.form.rows[0].thisQty = 2
  triggerBeforeUnload()
  seed.unmount()

  // 同一组件实例：先开 A 并修改，再点取消关闭 A（清除 A，不影响 B）
  const inst = mountSourceDialog()
  await inst.api.open({ sourceId: 'A', qty: 5 })
  assert.equal(env.confirmCalls.length, 0)
  inst.api.form.rows[0].thisQty = 4
  triggerBeforeUnload() // 让 A 的 writtenHere 变成 true
  inst.api.close() // 取消关闭 A
  await flush()

  // 再开 A：已取消，不再提示
  await inst.api.open({ sourceId: 'A', qty: 5 })
  assert.equal(env.confirmCalls.length, 0)
  inst.api.close()
  await flush()

  // 再开 B：writtenHere/offered 已重置，仍能提示并恢复 B 自己的草稿
  await inst.api.open({ sourceId: 'B', qty: 5 })
  assert.equal(env.confirmCalls.length, 1)
  assert.equal(inst.api.form.rows[0].thisQty, 2)
  inst.unmount()
})

test('#14 恢复确认弹窗异步等待期间切关并重开另一张单据，旧确认不会污染新单据', async () => {
  env.reset()
  const seed = mountSourceDialog()
  await seed.api.open({ sourceId: 'A', qty: 5 })
  seed.api.form.rows[0].thisQty = 1
  triggerBeforeUnload()
  seed.unmount()

  let resolveConfirm
  env.confirmHandler = () => new Promise((r) => { resolveConfirm = r })

  const inst = mountSourceDialog()
  await inst.api.open({ sourceId: 'A', qty: 5 })
  assert.equal(env.confirmCalls.length, 1)

  // 用户未点确认就关掉 A 并打开 B（初值同样是 5）
  inst.api.close()
  await inst.api.open({ sourceId: 'B', qty: 5 })
  // 此时旧的确认框延迟 resolve
  resolveConfirm('confirm')
  await flush()

  assert.equal(inst.api.form.rows[0].thisQty, 5)
  inst.unmount()
})

test('#14 身份未就绪（返回 null）时不读不写草稿', async () => {
  env.reset()
  const inst = mountComposable('AsyncDialog', () => {
    const visible = ref(false)
    const id = ref(null)
    const form = reactive({ note: '' })
    const guard = useUnsavedChanges(form, visible, { identity: () => id.value })
    return { visible, id, form, guard }
  })
  inst.api.visible.value = true
  inst.api.form.note = '未就绪改动'
  triggerBeforeUnload()
  assert.deepEqual(storage.keys(), [])
  inst.unmount()
  assert.deepEqual(storage.keys(), [])
})

test('#14 旧版无身份草稿不恢复并会被清掉；草稿体身份缺失或篡改时也不恢复并清掉；过期草稿可清理', async () => {
  env.reset()
  const baseKey = `${DRAFT_PREFIX}localhost:5173:u1:/stock-out:SourceInvDocDialog:1`
  const baseline = JSON.stringify({ docDate: '2026-12-16', fromWarehouseId: 'wh-1', remark: '', rows: [{ materialSkuId: 'sku-1', sourceItemId: null, thisQty: 5 }] })
  const data = { docDate: '2026-12-16', fromWarehouseId: 'wh-1', remark: '旧草稿', rows: [{ materialSkuId: 'sku-1', sourceItemId: null, thisQty: 4 }] }

  // 1. 写入旧版无身份键
  saveDraft(baseKey, baseline, data)
  // 2. 写入带身份键但草稿体缺少 identity
  const missingIdKey = scopedDraftKey(baseKey, 'C1:PRODUCTION:A:ISSUE_OUT:')
  saveDraft(missingIdKey, baseline, data)
  // 3. 写入带身份键但草稿体 identity 被篡改
  const wrongIdKey = scopedDraftKey(baseKey, 'C1:PRODUCTION:B:ISSUE_OUT:')
  saveDraft(wrongIdKey, baseline, data, 'C1:PRODUCTION:OTHER:ISSUE_OUT:')
  // 4. 写入一条无关的非草稿键 + 一条已过期草稿 + 一条有效草稿
  storage.setItem('lingmao-theme', 'warm')
  const expiredKey = `${DRAFT_PREFIX}localhost:5173:u1:/old:X:1`
  storage.setItem(expiredKey, JSON.stringify({ at: Date.now() - DRAFT_TTL - 1000, baseline: '{}', data: {} }))
  const freshKey = `${DRAFT_PREFIX}localhost:5173:u1:/keep:X:1`
  saveDraft(freshKey, '{}', { a: 1 })

  const inst = mountSourceDialog()
  // 旧版无身份草稿在初始化时即被清掉
  assert.equal(storage.getItem(baseKey), null)

  await inst.api.open({ sourceId: 'A', qty: 5 })
  assert.equal(env.confirmCalls.length, 0)
  assert.equal(inst.api.form.rows[0].thisQty, 5)
  assert.equal(storage.getItem(missingIdKey), null)
  inst.api.close()

  await inst.api.open({ sourceId: 'B', qty: 5 })
  assert.equal(env.confirmCalls.length, 0)
  assert.equal(inst.api.form.rows[0].thisQty, 5)
  assert.equal(storage.getItem(wrongIdKey), null)
  inst.unmount()

  // pruneExpiredDrafts 仅清理过期草稿，不删有效草稿和非草稿键
  const now = Date.now()
  storage.setItem(expiredKey, JSON.stringify({ at: now - DRAFT_TTL - 1, baseline: '{}', data: {} }))
  const removed = pruneExpiredDrafts(now)
  assert.ok(removed >= 1)
  assert.equal(storage.getItem(expiredKey), null)
  assert.notEqual(storage.getItem(freshKey), null)
  assert.equal(storage.getItem('lingmao-theme'), 'warm')
})

test('#14 不传 identity 的老用法（整页表单与普通对话框）行为不变', async () => {
  env.reset()
  env.route.path = '/styles/new'
  const page1 = mountComposable('StyleForm', () => {
    const form = reactive({ name: '初期' })
    const guard = useUnsavedChanges(form)
    return { form, guard }
  })
  page1.api.form.name = '已修改'
  triggerBeforeUnload()
  page1.unmount()

  const legacyKey = `${DRAFT_PREFIX}localhost:5173:u1:/styles/new:StyleForm:1`
  const saved = readDraft(legacyKey)
  assert.ok(saved)
  assert.equal(saved.identity, undefined)

  const page2 = mountComposable('StyleForm', () => {
    const form = reactive({ name: '初期' })
    const guard = useUnsavedChanges(form)
    return { form, guard }
  })
  await flush()
  assert.equal(env.confirmCalls.length, 1)
  assert.equal(page2.api.form.name, '已修改')
  page2.unmount()

  // 普通对话框（不传 identity）
  env.reset()
  env.route.path = '/colors'
  const dlg1 = mountComposable('PlainDialog', () => {
    const visible = ref(false)
    const form = reactive({ code: '' })
    const guard = useUnsavedChanges(form, visible)
    return { visible, form, guard }
  })
  dlg1.api.visible.value = true
  dlg1.api.form.code = 'BK'
  triggerBeforeUnload()
  dlg1.unmount()

  const dlg2 = mountComposable('PlainDialog', () => {
    const visible = ref(false)
    const form = reactive({ code: '' })
    const guard = useUnsavedChanges(form, visible)
    return { visible, form, guard }
  })
  dlg2.api.visible.value = true
  await flush()
  assert.equal(env.confirmCalls.length, 1)
  assert.equal(dlg2.api.form.code, 'BK')
  dlg2.unmount()
})

test('#14 对话框/页签不关闭时原地切换目标（如报工切节点、资料包切版本），不串且各自保留/恢复', async () => {
  env.reset()
  env.route.path = '/production/100'
  // 预置节点 N2 的草稿
  const seed = mountComposable('ProdNodeDialogs', () => {
    const visible = ref(false)
    const nodeId = ref(null)
    const form = reactive({ remark: '' })
    const guard = useUnsavedChanges(form, visible, { identity: () => nodeId.value })
    return { visible, nodeId, form, guard }
  })
  seed.api.visible.value = true
  seed.api.nodeId.value = 'N2'
  seed.api.form.remark = ''
  seed.api.guard.markSaved()
  seed.api.form.remark = 'N2 未保存备注'
  triggerBeforeUnload()
  seed.unmount()

  const inst = mountComposable('ProdNodeDialogs', () => {
    const visible = ref(false)
    const nodeId = ref(null)
    const form = reactive({ remark: '' })
    const guard = useUnsavedChanges(form, visible, { identity: () => nodeId.value })
    return { visible, nodeId, form, guard }
  })
  // 打开 N1 并修改，确认放弃后原地切到 N2（不关闭对话框）
  inst.api.visible.value = true
  inst.api.nodeId.value = 'N1'
  inst.api.form.remark = ''
  inst.api.guard.markSaved()
  assert.equal(env.confirmCalls.length, 0)
  inst.api.form.remark = 'N1 临时备注'
  triggerBeforeUnload()
  inst.api.guard.discardDraft()

  // 原地切到 N2
  inst.api.nodeId.value = 'N2'
  inst.api.form.remark = ''
  inst.api.guard.markSaved()
  await flush()
  assert.equal(env.confirmCalls.length, 1)
  assert.equal(inst.api.form.remark, 'N2 未保存备注')
  inst.unmount()
})

test('#14 identity 闭包引用在 useUnsavedChanges 之后声明的 computed 不会在 setup 阶段触发 TDZ', async () => {
  env.reset()
  const inst = mountComposable('LateComputedDialog', () => {
    const visible = ref(false)
    const form = reactive({ v: '' })
    const guard = useUnsavedChanges(form, visible, { identity: () => lateId.value })
    const lateId = computed(() => 'target-1')
    return { visible, form, guard }
  })
  inst.api.visible.value = true
  inst.api.form.v = 'ok'
  triggerBeforeUnload()
  assert.ok(storage.keys().some((k) => k.includes('target-1')))
  inst.unmount()
})
