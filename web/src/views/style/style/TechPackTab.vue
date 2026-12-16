<script setup lang="ts">
import { useLatestRequest } from '@/composables/useLatestRequest'
import ThumbImage from '@/components/ThumbImage.vue'
import { computed, h, nextTick, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox, type TableInstance } from 'element-plus'
import { techPackApi } from '@/api/techpack'
import BatchBar from '@/components/BatchBar.vue'
import BlankState from '@/components/BlankState.vue'
import DataPick, { type PickedRows } from '@/components/DataPick.vue'
import DocLogList from '@/components/DocLogList.vue'
import StatusTag from '@/components/StatusTag.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import { reloadOnConflict, showSilentError } from '@/components/doc/docUtils'
import { showBizError } from '@/composables/useBizError'
import { useDict } from '@/composables/useDict'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { useUserStore } from '@/stores/user'
import { materialApi } from '@/api/basic'
import { MATERIAL_SOURCE_LABEL, type MaterialGroupPickRow, type MaterialGroupPickSku, type MaterialSource } from '@/types/basic'
import type { FileVO } from '@/types/system'
import {
  COST_MODE,
  PACK_STATUS,
  TECH_PACK_LOG_ACTIONS,
  packName,
  type BomItem,
  type BomSku,
  type BomSkuMode,
  type CostItemForm,
  type CostMode,
  type CostRow,
  type CraftForm,
  type PackFileForm,
  type PublishProblem,
  type TechPackAction,
  type TechPackBrief,
  type TechPackCost,
  type TechPackDetail,
  type TechPackOverview,
  type TechPackSaveForm,
} from '@/types/techpack'
import { formatDateTime, formatMoney, formatPrice, formatQty } from '@/utils/format'
import { ApiError } from '@/utils/request'
import { confirmRemove, orNull } from '@/views/basic/common'
import BomCopyDialog from './BomCopyDialog.vue'
import BomCostCard from './BomCostCard.vue'
import BomEditCell from './BomEditCell.vue'
import BomImportDialog, { type BomImportApply } from './BomImportDialog.vue'
import BomPartSelect from './BomPartSelect.vue'
import BomColorCell from './BomColorCell.vue'
import BomSpecCell from './BomSpecCell.vue'
import BomRowDialog, { type BomDraftRow } from './BomRowDialog.vue'
import { colorColumnSpan, isMergedColorRow } from './bomColorway'
import { BOM_OWNERS, BOM_OWNER_TITLE, useBomOwner, type BomOwner } from './bomOwner'
import {
  bomCostSummary,
  buildImportedBomRows,
  centsToYuan,
  cloneData,
  copyRowsFromPack,
  displayRefPrice,
  formatFillDownMessage,
  hasSkuRefPrice,
  planFillDown,
  rowCostCents,
  sumRowsCostCents,
  type BomInlineField,
} from './bomTable'
import CraftTab from './CraftTab.vue'
import { hydrateCraftDraft, prepareCraftForm, type CraftDraft } from './craftRuns'

/**
 * 款式详情的"资料包"页签（docs/api/01 §1.1、§4，原型 TechPack）：版本条、版本信息、三个子页签（物料清单、工艺单、核价）+ 操作记录。
 *
 *   <TechPackTab ref="techPack" :style-id="id" :style-code="s.code" :style-name="s.name" :overview="tpOverview" @changed="loadOverview" />
 *   techPack.value?.open(packId, 'cost')      别处要切到某一版的某个子页签（基本信息里点"资料包核价"）
 *
 * - 版本：地址上的 techPackId 只在第一次进来、或者地址变了时用；之后按用户自己选的，概况刷新（保存、生效后）不跳回地址那一版。
 *   新建、修订以后切到新的那一版；删了草稿回到 defaultPackId。overview 由款式详情取，这里改了东西发 changed 让它重取
 * - 子页签共用一份表单、一个"保存"（物料清单、工艺单文件、核价的手填部分）；只有 actions 里有 edit 的草稿能改。
 *   没保存的修改：换版本先问，离开由 useUnsavedChanges 管（工艺单传到一半也算）
 * - 参考单价、单件成本、加工费、核价都按 techpack:cost:query 控制；无权保存省略财务字段
 * - 核价按上次保存的算（01 §6），改了没保存时提示一句
 * - 工艺单是上传的文件（RFC 011）：TechPackFiles；物料清单能从甲方的 BOM 表导入：BomImportDialog
 * - 生效前检查（RFC 026 §1）：能生效的人看草稿时，版本信息下面一条"生效前还差 N 处"，按上次保存的内容查（打开、保存后重查）；
 *   点物料清单的那一条跳到那一行、闪一下。改了没保存时只列不跳（行号可能已经变了）
 */
const props = defineProps<{
  styleId: string
  styleCode: string
  styleName: string
  styleImage?: FileVO | null
  sizeGroupName?: string
  skuCount?: number
  overview: TechPackOverview | null
}>()

const emit = defineEmits<{
  changed: []
  styleChanged: []
}>()

const route = useRoute()
const user = useUserStore()

const bomParts = useDict('bom_part')
const units = useDict('unit')

type SubTab = 'bom' | 'files' | 'cost' | 'logs'
const SUB_TABS: readonly SubTab[] = ['bom', 'files', 'cost', 'logs']

const canSeeCost = computed(() => user.hasPerm('techpack:cost:query'))
const activePackId = ref<string | null>(null)
const subTab = ref<SubTab>('bom')
const bomView = ref<'bom' | 'color'>('bom')
const viewColorId = ref<string | undefined>(undefined)
const costColorId = ref<string | undefined>(undefined)

const loading = ref(false)
const saving = ref(false)
const detail = ref<TechPackDetail | null>(null)
const costData = ref<TechPackCost | null>(null)
const costState = ref<'idle' | 'loading' | 'ready' | 'error' | 'forbidden'>('idle')
const costDraftPackId = ref<string | null>(null)
const loadError = ref<string | null>(null)
const inspectedBomId = ref<string | null>(null)
const inspectedBom = computed(() => draft.bomItems.find((row) => row.id === inspectedBomId.value) ?? null)
const inspectedSkus = computed(() => (inspectedBom.value?.skus ?? []).filter((sku) => bomView.value !== 'color' || sku.colorId == null || sku.colorId === viewColorId.value))

let craftRowKeySeq = 0
const nextCraftRowKey = () => `cr-${++craftRowKeySeq}`
const craftTabRef = ref<InstanceType<typeof CraftTab>>()

/** 子页签共用的表单（草稿能改的部分） */
const draft = reactive({
  versionNote: '',
  utilPct: null as number | null,
  bomItems: [] as BomItem[],
  files: [] as PackFileForm[],
  craft: hydrateCraftDraft(null, nextCraftRowKey) as CraftDraft,
  costMode: 'OUTSOURCE' as CostMode,
  buyPrice: null as number | null | undefined,
  laborPrice: null as number | null | undefined,
  laborNote: '',
  costItems: [] as CostItemForm[],
})

/** 尺寸表/本次导入工艺单之外的已保存快照，用于在换尺码组前判断是否有其他未保存修改（01 §4.3） */
const savedOtherSnapshot = ref('')
function otherSnapshotOf() {
  return JSON.stringify({
    versionNote: draft.versionNote,
    utilPct: draft.utilPct,
    bomItems: draft.bomItems,
    nonCraftSheetFiles: draft.files.filter((f) => f.category !== 'CRAFT_SHEET'),
    costMode: draft.costMode,
    buyPrice: draft.buyPrice,
    laborPrice: draft.laborPrice,
    laborNote: draft.laborNote,
    costItems: draft.costItems,
  })
}
const hasOtherUnsavedChanges = () => otherSnapshotOf() !== savedOtherSnapshot.value

const editable = computed(() => detail.value?.actions.includes('edit') ?? false)
const { ownerOf: bomOwnerOf, canFill: canFillBom, canFillAny: canFillBomAny, pickParams: bomPickParams } = useBomOwner()
/** 物料清单分两块（RFC 012 §3，甲方 11-21 改分工）：开发填的主料和工艺、生产填的辅料，按物料类型分；没有这一块权限的只读 */
const bomBlocks = computed(() => {
  const firstColorId = detail.value?.colors[0]?.id ?? null
  const baseSize = detail.value?.baseSize ?? ''
  return BOM_OWNERS.map((owner) => {
    const rows = draft.bomItems.filter((b) => bomOwnerOf(b.materialType) === owner)
    return {
      owner,
      title: BOM_OWNER_TITLE[owner],
      rows,
      editable: editable.value && canFillBom(owner),
      subtotal: centsToYuan(sumRowsCostCents(rows, firstColorId, baseSize)),
    }
  })
})
/** 页签顶部的预估单件成本卡（RFC 030 §3）：按草稿实时算，算法和后端 CostCalculator 一致 */
const bomCost = computed(() =>
  bomCostSummary(draft.bomItems, {
    firstColorId: detail.value?.colors[0]?.id ?? null,
    baseSize: detail.value?.baseSize ?? '',
    costReady: costState.value === 'ready' && costDraftPackId.value === detail.value?.id,
    costMode: draft.costMode,
    buyPrice: draft.buyPrice,
    buyPriceDefault: costData.value?.buyPriceDefault ?? null,
    laborPrice: draft.laborPrice,
    costItems: draft.costItems,
  }),
)
/**
 * 两块连着编号（主料 1…n，辅料接着往下），存的时候也按这个顺序交：后端报"物料清单第 N 行"的 N 和页面上的 # 对得上
 * （原来各块从 1 编、交上去是混着的，报错行号对不上，走查 T-8a56c5）
 */
const bomOrdered = computed(() => {
  const inBlocks = bomBlocks.value.flatMap((b) => b.rows)
  return [...inBlocks, ...draft.bomItems.filter((b) => !inBlocks.includes(b))]
})
function bomStart(owner: BomOwner): number {
  let n = 0
  for (const b of bomBlocks.value) {
    if (b.owner === owner) return n
    n += b.rows.length
  }
  return n
}
const guard = useUnsavedChanges(() => (editable.value ? draft : null), undefined, {
  identity: () => detail.value?.id ?? null,
  ready: () => !loading.value && (!canSeeCost.value || costState.value !== 'loading') && !!detail.value?.id,
})
const can = (act: TechPackAction) => detail.value?.actions.includes(act) ?? false

function hydrateDraft(d: TechPackDetail) {
  draft.versionNote = d.versionNote ?? ''
  draft.utilPct = d.utilPct
  draft.bomItems = cloneData(d.bomItems)
  draft.files = d.files.map((f) => ({ ...f }))
  draft.craft = hydrateCraftDraft(d.craft, nextCraftRowKey)
  draft.costMode = 'OUTSOURCE'
  draft.buyPrice = null
  draft.laborPrice = null
  draft.laborNote = ''
  draft.costItems = []
  savedOtherSnapshot.value = otherSnapshotOf()
  craftTabRef.value?.resetImportSession()
  guard.markSaved()
}

/** 主表和核价独立加载；核价失败不构造核价内容，未授权时请求层省略 cost。 */
let costSeq = 0
let loadSeq = 0
const costRequest = useLatestRequest()
async function loadCost(packId: string, colorId?: string) {
  const read = costRequest.begin()
  const current = ++costSeq
  if (!canSeeCost.value) { costState.value = 'forbidden'; costData.value = null; return }
  costState.value = 'loading'
  try {
    const result = await read.run(() => techPackApi.cost(packId, colorId))
    if (!read.current()) return
    if (current !== costSeq || activePackId.value !== packId || detail.value?.id !== packId) return
    costData.value = result
    costColorId.value = result.colorId ?? colorId
    if (costDraftPackId.value !== packId) {
      const wasDirty = guard.dirty.value
      draft.costMode = result.costMode
      draft.buyPrice = result.buyPrice
      draft.laborPrice = result.laborPrice
      draft.laborNote = result.laborNote ?? ''
      draft.costItems = result.otherItems.map((it) => ({ name: it.name, amount: it.amount, remark: it.remark }))
      costDraftPackId.value = packId
      if (!wasDirty) {
        savedOtherSnapshot.value = otherSnapshotOf()
        guard.markSaved()
      }
    }
    costState.value = 'ready'
  } catch {
    if (!read.current()) return
    if (current !== costSeq || activePackId.value !== packId) return
    costState.value = 'error'
    costData.value = null
  }
}

const packRequest = useLatestRequest()
let loadedPackRead: ReturnType<typeof packRequest.begin> | undefined
// ---------- 生效前检查（RFC 026 §1） ----------
/** null = 不查（不是草稿、不能生效、还没查回来） */
const publishCheck = ref<PublishProblem[] | null>(null)
const PROBLEMS_SHOWN = 5
const showAllProblems = ref(false)
const showAllReminders = ref(false)
let checkSeq = 0
async function loadPublishCheck(d: TechPackDetail) {
  const seq = ++checkSeq
  publishCheck.value = null
  showAllProblems.value = false
  showAllReminders.value = false
  if (d.status !== 'DRAFT' || !d.actions.includes('publish')) return
  try {
    const problems = await techPackApi.publishCheck(d.id, { silent: true })
    if (seq === checkSeq && detail.value?.id === d.id) publishCheck.value = problems
  } catch {
    // 只是提前提醒，查不到就不出；点生效时后端照样查
  }
}
const blockingProblems = computed(() => (publishCheck.value ?? []).filter((p) => p.blocking !== false))
const reminderProblems = computed(() => (publishCheck.value ?? []).filter((p) => p.blocking === false))
const shownBlocking = computed(() => (showAllProblems.value ? blockingProblems.value : blockingProblems.value.slice(0, PROBLEMS_SHOWN)))
const shownReminders = computed(() => (showAllReminders.value ? reminderProblems.value : reminderProblems.value.slice(0, PROBLEMS_SHOWN)))
/** 改了没保存：行号可能和页面上的对不上，只列不跳 */
const problemRowItem = (p: PublishProblem, ignoreDirty = false) =>
  (p.kind !== 'SIZE_CHART' && p.kind !== 'CRAFT_TEXT' && p.row > 0 && (ignoreDirty || !guard.dirty.value) ? bomOrdered.value[p.row - 1] : undefined)
function problemText(p: PublishProblem) {
  if (p.kind === 'SIZE_CHART' || p.kind === 'CRAFT_TEXT' || p.row <= 0) return p.message
  const item = problemRowItem(p)
  return item ? `第 ${p.row} 行 ${item.materialName}：${p.message}` : `第 ${p.row} 行：${p.message}`
}
function canJumpProblem(p: PublishProblem, ignoreDirty = false): boolean {
  if (!ignoreDirty && guard.dirty.value) return false
  if (p.kind === 'SIZE_CHART') return true
  if (p.kind === 'CRAFT_TEXT') return !!p.section
  return !!problemRowItem(p, ignoreDirty)
}
const tpRoot = ref<HTMLElement>()
/**
 * 正在直接改的格子、开着"⋯"菜单的行（RFC 030 §1、§6）。要声明在 loadPack 前面：
 * 页签一建好就立即加载版本，loadPack 会清这两个，声明在后面会抛 "Cannot access before initialization"
 */
const editingCell = ref<{ block: BomOwner; rowId: string; field: BomInlineField } | null>(null)
const openMenuRowId = ref<string | null>(null)
const flashBomIds = ref<Set<string>>(new Set())
let flashTimer: ReturnType<typeof setTimeout> | undefined
async function flashRows(ids: string[], scrollFirst = false) {
  flashBomIds.value = new Set(ids)
  clearTimeout(flashTimer)
  flashTimer = setTimeout(() => { flashBomIds.value = new Set() }, 2400)
  if (scrollFirst && ids[0]) {
    await nextTick()
    tpRoot.value?.querySelector(`.bom-row-${CSS.escape(ids[0])}`)?.scrollIntoView({ block: 'center', behavior: 'smooth' })
  }
}
async function gotoProblem(p: PublishProblem, ignoreDirty = false) {
  if (p.kind === 'SIZE_CHART') {
    subTab.value = 'files'
    await nextTick()
    await craftTabRef.value?.focusSizeChart(p.size)
    return
  }
  if (p.kind === 'CRAFT_TEXT' && p.section) {
    subTab.value = 'files'
    await nextTick()
    await craftTabRef.value?.focusSection(p.section)
    return
  }
  const item = problemRowItem(p, ignoreDirty)
  if (!item) return
  subTab.value = 'bom'
  bomView.value = 'bom'
  await flashRows([item.id], true)
}
const bomRowClass = ({ row }: { row: BomItem }) => `bom-row-${row.id}${flashBomIds.value.has(row.id) ? ' bom-flash' : ''}`
/** 款色一列合并（RFC 031 §1）：固定 / 随尺码的行把各款色列合成一格，按 columnKey 判断不依赖列序号 */
function bomSpanMethod({ row, column }: { row: BomItem; column: { columnKey?: string } }) {
  return colorColumnSpan(row, column.columnKey, detail.value?.colors ?? [])
}

/** keepView：页面不清空（详情先留着，工艺单页签不卸载）。换尺码组以后重取用：工艺单页签接着要用同一份文件再认一遍 */
async function loadPack(packId: string, opts: { keepView?: boolean } = {}) {
  const read = packRequest.begin()
  costRequest.cancel()
  const current = ++loadSeq
  ++costSeq
  costDraftPackId.value = null
  costData.value = null
  costState.value = 'idle'
  loadError.value = null
  inspectedBomId.value = null
  editingCell.value = null
  openMenuRowId.value = null
  loading.value = true
  if (!opts.keepView) detail.value = null
  try {
    const d = await read.run(() => techPackApi.get(packId))
    if (!read.current()) return
    if (current !== loadSeq || activePackId.value !== packId) return
    detail.value = d
    loadedPackRead = read
    viewColorId.value = d.colors[0]?.id
    hydrateDraft(d)
    void loadPublishCheck(d)
    void loadCost(packId, costColorId.value && d.colors.some((c) => c.id === costColorId.value) ? costColorId.value : d.colors[0]?.id)
  } catch (e) {
    if (!read.current()) return
    if (current === loadSeq) loadError.value = e instanceof Error ? e.message : '资料包加载失败'
  } finally {
    if (read.current() && current === loadSeq) loading.value = false
  }
}

// ---------- 选哪一版：地址参数只在第一次、地址变了时用（01 §1.1） ----------
const stylePath = `/styles/${props.styleId}`
const queryId = (value: unknown) => (typeof value === 'string' && /^\d+$/.test(value) ? value : null)
/** 地址上要的版本，等概况到了再切，切过就清掉 */
let wantedPackId: string | null = queryId(route.query.techPackId)
const initialSub = route.query.sub
if (typeof initialSub === 'string' && (SUB_TABS as readonly string[]).includes(initialSub)) subTab.value = initialSub as SubTab

function pickPack() {
  const ov = props.overview
  if (!ov) return
  const has = (id: string | null): id is string => id != null && ov.packs.some((p) => p.id === id)
  let target: string | null
  if (has(wantedPackId)) target = wantedPackId
  else target = has(activePackId.value) ? activePackId.value : ov.defaultPackId
  wantedPackId = null
  if (target == null) {
    activePackId.value = null
    detail.value = null
    guard.markSaved()
    return
  }
  if (target !== activePackId.value || !detail.value) void switchPack(target)
}

watch(() => props.overview, pickPack, { immediate: true })

// 页签留着、别处带着 ?techPackId=&sub= 又点进来（1005 清单里点了另一版）
watch(
  () => [route.query.techPackId, route.query.sub] as const,
  ([pid, sub]) => {
    if (route.path !== stylePath) return
    if (typeof sub === 'string' && (SUB_TABS as readonly string[]).includes(sub)) subTab.value = sub as SubTab
    const want = queryId(pid)
    if (want != null && want !== activePackId.value) {
      wantedPackId = want
      pickPack()
    }
  },
)

/** 切到某一版的某个子页签（款式详情里点"资料包核价"） */
async function open(packId: string, sub?: SubTab) {
  if (sub) subTab.value = sub
  if (packId !== activePackId.value) await switchPack(packId)
}
defineExpose({ open })

const activeBrief = computed<TechPackBrief | undefined>(() => props.overview?.packs.find((p) => p.id === activePackId.value))

/** 换版本：有没保存的修改先问 */
async function switchPack(id: string) {
  if (saving.value) return
  if (id === activePackId.value && detail.value) return
  if (guard.dirty.value && detail.value) {
    try {
      await ElMessageBox.confirm(`${packName(detail.value)} 有没保存的修改，不要了吗？`, '换版本', {
        confirmButtonText: '不要了',
        cancelButtonText: '继续编辑',
        confirmButtonClass: 'el-button--danger',
      })
    } catch {
      return
    }
    guard.discardDraft()
  }
  guard.discardUploads()
  activePackId.value = id
  await loadPack(id)
}

// ---------- 新建、修订、保存、生效、删除 ----------

/** 一个版本都还没有、又能建：出"建生产 BOM"（有了版本走修订） */
const canCreate = computed(() => !!props.overview?.creatable && !props.overview.packs.length)

/** 新建、修订出来的新草稿：切过去，再让款式详情重取概况（概况到了 pickPack 看到它已经是当前的，不再切） */
async function gotoNew(newId: string, message: string) {
  ElMessage.success(message)
  guard.markSaved()
  activePackId.value = newId
  await loadPack(newId)
  emit('changed')
}

async function createPack() {
  const newId = await techPackApi.create(props.styleId)
  await gotoNew(newId, '建了生产 BOM 草稿，填好点「生效」')
}

async function revisePack() {
  if (!detail.value) return
  const newId = await techPackApi.revise(detail.value.id)
  await gotoNew(newId, `修订出 ${packName({ version: detail.value.version + 1 })}，物料清单、工艺单、核价都带过来了，改完点「生效」`)
}

function buildSaveForm(craftForm: CraftForm): TechPackSaveForm {
  const d = detail.value!
  return {
    versionLock: d.versionLock,
    versionNote: orNull(draft.versionNote),
    utilPct: draft.utilPct,
    bomItems: bomOrdered.value.map((b) => ({
      id: /^[1-9]\d*$/.test(b.id) ? b.id : undefined,
      part: b.part,
      materialId: b.materialId,
      skuMode: b.skuMode,
      usageMode: b.usageMode,
      usageQty: b.usageMode === 'UNIFORM' ? b.usageQty : null,
      sizeUsages: b.usageMode === 'BY_SIZE' ? b.sizeUsages : {},
      lossPct: b.lossPct,
      source: b.source,
      supplierId: b.supplierId,
      refPrice: b.refPrice,
      priceSourceId: b.priceSourceId,
      priceTaxIncluded: b.priceTaxIncluded,
      priceFreightIncluded: b.priceFreightIncluded,
      remark: orNull(b.remark),
      skus: b.skus.map((sk) => ({ colorId: sk.colorId, sizeCode: sk.sizeCode, materialSkuId: sk.materialSkuId, refPrice: sk.refPrice })),
    })),
    files: draft.files,
    craft: craftForm,
    // 未载入核价时不构造它；无权限时请求层完全省略 cost，服务器保留既有值。
    cost: canSeeCost.value && costDraftPackId.value === d.id
      ? {
          costMode: draft.costMode,
          buyPrice: draft.buyPrice,
          laborPrice: draft.laborPrice,
          laborNote: orNull(draft.laborNote),
          items: draft.costItems.filter((i) => i.name.trim()).map((i) => ({ name: i.name.trim(), amount: i.amount, remark: orNull(i.remark) })),
        }
      : null,
  }
}

/** 保存草稿。返回新的 versionLock（生效接着用），没存上返回 null */
async function saveDraft(toast = true): Promise<number | null> {
  const d = detail.value
  if (!d || saving.value) return null
  const craftPrepared = prepareCraftForm(draft.craft, d.sizes)
  if (!craftPrepared.ok) {
    ElMessage.error(craftPrepared.errors[0]!)
    subTab.value = 'files'
    return null
  }
  saving.value = true
  try {
    if (!(await guard.waitForUploads())) return null
    const lock = await techPackApi.save(d.id, buildSaveForm(craftPrepared.form))
    guard.markSaved()
    if (toast) ElMessage.success(`${packName(d)} 已保存`)
    // 重新取一次：单件成本、核价以后端算的为准
    await loadPack(d.id)
    emit('changed')
    return lock
  } catch (e) {
    // 别人改过、已经生效了：重新取一遍（消息 request.ts 弹过了）
    if (reloadOnConflict(e, () => loadPack(d.id))) return null
    if (!(e instanceof ApiError)) throw e
    return null
  } finally {
    saving.value = false
  }
}

async function saveBeforeExport(): Promise<boolean> {
  return (await saveDraft()) !== null
}

async function reloadAfterSwitchSizeGroup(): Promise<void> {
  const id = detail.value?.id
  if (id) await loadPack(id, { keepView: true })
  emit('styleChanged')
}

/** 纸样的文件（地址去掉签名）：修订带过来的是同一份文件，地址一样 */
const patternKeys = (files: { category: string; url: string }[]) =>
  files.filter((f) => f.category === 'PATTERN').map((f) => f.url.split('?')[0]!).sort()

/** 纸样和现在生效的那一版是同一份文件（修订以后没换过）：返回那一版的名字，生效前提醒一句（RFC 012 §2.6） */
async function samePatternAs(d: TechPackDetail): Promise<string | null> {
  const effective = props.overview?.packs.find((p) => p.status === 'EFFECTIVE' && p.stage === d.stage && p.id !== d.id)
  const mine = patternKeys(draft.files)
  if (!effective || !mine.length) return null
  const theirs = patternKeys(await techPackApi.files(effective.id))
  return mine.join('\n') === theirs.join('\n') ? packName(effective) : null
}

/**
 * 生效：有没保存的修改先存。检查没过的一次列全（1000 + PublishProblem[]，弹清单）。
 * 不拦、只提醒的：工艺单的提醒（RFC 033 §3.4，点链接直接跳过去）、辅料还没填、纸样和上一版一样（RFC 012 §3.3、§2.6）；
 * 不再单独问"还没有工艺单"
 */
async function publishPack() {
  let d = detail.value
  if (!d) return
  let lock: number | null = d.versionLock
  if (guard.dirty.value) {
    lock = await saveDraft(false)
    if (lock == null) return
    d = detail.value
    if (!d) return
    try {
      const fresh = await techPackApi.publishCheck(d.id, { silent: true })
      if (detail.value?.id === d.id) publishCheck.value = fresh
    } catch {
      // 查不到提醒时直接继续生效
    }
  }

  const currentBlocking = blockingProblems.value
  const currentReminders = reminderProblems.value
  const extraNotes: string[] = []
  if (!draft.bomItems.some((b) => bomOwnerOf(b.materialType) === 'PROD')) extraNotes.push('辅料（生产填）还没填。生效以后要补得修订。')
  const samePattern = await samePatternAs(d)
  if (samePattern) extraNotes.push(`纸样和 ${samePattern} 是同一份文件，版型没改过吗？`)

  // 只剩提醒（没有拦生效的问题）时，确认框列出提醒和跳转链接，按钮"还是生效"
  if (!currentBlocking.length && (currentReminders.length || extraNotes.length)) {
    let jumped = false
    const nodes = [
      ...currentReminders.map((p) =>
        h(
          'p',
          { style: 'margin: 0 0 6px' },
          canJumpProblem(p, true)
            ? h(
                'button',
                {
                  type: 'button',
                  style: 'padding:0;font:inherit;color:var(--lm-accent);cursor:pointer;background:none;border:0;text-align:left',
                  onClick: () => {
                    jumped = true
                    ElMessageBox.close()
                    void gotoProblem(p, true)
                  },
                },
                problemText(p),
              )
            : problemText(p),
        ),
      ),
      ...extraNotes.map((n) => h('p', { style: 'margin: 0 0 6px' }, n)),
    ]
    try {
      await ElMessageBox.confirm(h('div', nodes), `生效 ${packName(d)}`, {
        confirmButtonText: '还是生效',
        cancelButtonText: '先不生效',
      })
    } catch {
      return
    }
    if (jumped) return
  }

  saving.value = true
  try {
    await techPackApi.publish(d.id, lock, { silent: true })
    ElMessage.success(`${packName(d)} 已生效`)
    await loadPack(d.id)
    emit('changed')
  } catch (e) {
    if (!(e instanceof ApiError)) throw e
    const problems = Array.isArray(e.data) && e.data.length && e.data.every((p) => typeof (p as PublishProblem).message === 'string')
      ? (e.data as PublishProblem[]) : null
    // 清单只给人看"行 / 问题"：kind、blocking、size、section 是页面跳转用的，不当成列
    if (problems) showBizError(e.code, e.message, problems.map((p) => ({ row: p.row, message: p.message })))
    else showSilentError(e)
    if (problems) publishCheck.value = problems
    reloadOnConflict(e, () => loadPack(d.id))
  } finally {
    saving.value = false
  }
}

async function removeDraft() {
  const d = detail.value
  if (!d) return
  await confirmRemove(`删除 ${packName(d)} 草稿`, '这一版改的内容都不要了，删除后找不回来；已生效的版本不受影响。')
  await techPackApi.remove(d.id)
  ElMessage.success(`已删除 ${packName(d)} 草稿`)
  guard.markSaved()
  // 概况重取后选 defaultPackId
  activePackId.value = null
  detail.value = null
  emit('changed')
}

/** 物料清单的一行在它那一块里上移、下移一格：和这一块里挨着的那行换位置 */
function moveBomRow(rows: BomItem[], row: BomItem, step: -1 | 1) {
  const neighbor = rows[rows.indexOf(row) + step]
  if (!neighbor) return
  const i = draft.bomItems.indexOf(row)
  const j = draft.bomItems.indexOf(neighbor)
  ;[draft.bomItems[i], draft.bomItems[j]] = [neighbor, row]
}

function removeBomRow(row: BomItem) {
  const idx = draft.bomItems.indexOf(row)
  if (idx !== -1) draft.bomItems.splice(idx, 1)
  if (editingCell.value?.rowId === row.id) editingCell.value = null
}

/** 复制一行（RFC 030 §6）：插在当前行下面、闪一下 */
function duplicateBomRow(row: BomItem) {
  const idx = draft.bomItems.indexOf(row)
  if (idx === -1) return
  const copy: BomItem = { ...cloneData(row), id: String(--tempId), seq: 0 }
  draft.bomItems.splice(idx + 1, 0, copy)
  void flashRows([copy.id])
}

/** 表内直接编辑与往下填（RFC 030 §1）；editingCell、openMenuRowId 声明在 loadPack 前面 */
watch([subTab, bomView, activePackId], () => {
  editingCell.value = null
  openMenuRowId.value = null
})

function isEditingCell(block: BomOwner, rowId: string, field: BomInlineField): boolean {
  return editingCell.value?.block === block && editingCell.value.rowId === rowId && editingCell.value.field === field
}
function startEditCell(block: BomOwner, rowId: string, field: BomInlineField) {
  editingCell.value = { block, rowId, field }
}
function cancelEditCell() {
  editingCell.value = null
}
function isFieldInlineEditable(row: BomItem, field: BomInlineField): boolean {
  if (field === 'usage') return row.usageMode !== 'BY_SIZE'
  if (field === 'price') return !hasSkuRefPrice(row)
  return true
}
function commitInlineEdit(
  blk: { owner: BomOwner; rows: BomItem[] },
  row: BomItem,
  field: BomInlineField,
  value: number | string | null,
  moveNext: boolean,
) {
  if (field === 'usage') row.usageQty = value as number | null
  else if (field === 'loss') row.lossPct = (value as number | null) ?? 0
  else if (field === 'price') row.refPrice = value as number | null
  else row.remark = value as string | null

  if (moveNext) {
    const idx = blk.rows.indexOf(row)
    const nextRow = idx >= 0 ? blk.rows.slice(idx + 1).find((r) => isFieldInlineEditable(r, field)) : undefined
    editingCell.value = nextRow ? { block: blk.owner, rowId: nextRow.id, field } : null
  } else {
    editingCell.value = null
  }
}
function onFillDown(blk: { owner: BomOwner; rows: BomItem[] }, row: BomItem, field: BomInlineField) {
  editingCell.value = null
  const plan = planFillDown(blk.rows, row, field)
  for (const target of plan.targets) {
    if (field === 'usage') target.usageQty = row.usageQty
    else if (field === 'loss') target.lossPct = row.lossPct
    else if (field === 'price') target.refPrice = row.refPrice ?? null
    else target.remark = row.remark
  }
  const valueText =
    field === 'usage'
      ? (row.usageQty == null ? '空' : formatPrice(row.usageQty))
      : field === 'loss'
        ? `${formatQty(row.lossPct)}%`
        : field === 'price'
          ? (row.refPrice == null ? '空' : formatPrice(row.refPrice))
          : (row.remark ?? '空')
  const feedback = formatFillDownMessage(field, valueText, plan)
  if (feedback.ok) {
    void flashRows(plan.targets.map((r) => r.id))
    ElMessage.success(feedback.text)
  } else {
    ElMessage.info(feedback.text)
  }
}

/** 一键填写（RFC 012 §5.5）：两块各自勾行，底下一个批量条，勾的行一起填用量或损耗。只改草稿，保存才算 */
const bomSelected = reactive<Record<BomOwner, BomItem[]>>({ DEV: [], PROD: [] })
const bomPicked = computed(() => [...bomSelected.DEV, ...bomSelected.PROD])
const bomTables: Partial<Record<BomOwner, TableInstance>> = {}
function bomTableRef(owner: BomOwner) {
  return (el: unknown) => {
    if (el) bomTables[owner] = el as TableInstance
    else delete bomTables[owner]
  }
}
function clearBomSelection() {
  BOM_OWNERS.forEach((owner) => bomTables[owner]?.clearSelection())
}

async function fillBom(field: 'usage' | 'loss') {
  const rows = bomPicked.value
  const usage = field === 'usage'
  let value: string
  try {
    ;({ value } = await ElMessageBox.prompt(
      usage ? `选中的 ${rows.length} 行都填这个用量，分码的行每个码都填这个数` : `选中的 ${rows.length} 行的损耗都改成这个百分数`,
      usage ? '填用量' : '填损耗',
      {
        confirmButtonText: '填上',
        cancelButtonText: '取消',
        inputPattern: usage ? /^\d{1,8}(\.\d{1,4})?$/ : /^(100(\.0{1,2})?|\d{1,2}(\.\d{1,2})?)$/,
        inputErrorMessage: usage ? '填不小于 0 的数，最多 4 位小数' : '填 0 到 100，最多 2 位小数',
      },
    ))
  } catch {
    return
  }
  const n = Number(value)
  for (const row of rows) {
    if (!usage) row.lossPct = n
    else if (row.usageMode === 'BY_SIZE') row.sizeUsages = Object.fromEntries(detail.value!.sizes.map((sz) => [sz, n]))
    else row.usageQty = n
  }
  clearBomSelection()
  ElMessage.success(`${rows.length} 行的${usage ? '用量' : '损耗'}填好了，保存以后才算数`)
}

// ---------- 物料清单批量删除、批量改来源 / 供应商 ----------
const BOM_SOURCE_OPTIONS = (Object.keys(MATERIAL_SOURCE_LABEL) as MaterialSource[]).filter((s) => s !== 'CUSTOMER_SUPPLIED')
const batchSourceVisible = ref(false)
const batchSourceSaving = ref(false)
const batchSourceForm = reactive({
  source: '' as MaterialSource | '',
  supplierId: null as string | null,
  supplierName: null as string | null,
  clearSupplier: false,
})
const batchSourceGuard = useUnsavedChanges(batchSourceForm, batchSourceVisible, {
  identity: () => {
    const ids = editablePickedRows.value.map((r) => r.id).sort()
    return detail.value?.id && ids.length ? `${detail.value.id}:${ids.join(',')}` : null
  },
})
const editablePickedRows = computed(() => bomPicked.value.filter((r) => canFillBom(bomOwnerOf(r.materialType))))
const skippedPickedCount = computed(() => bomPicked.value.length - editablePickedRows.value.length)
const batchSourceReady = computed(
  () => Boolean(batchSourceForm.source || batchSourceForm.supplierId || batchSourceForm.clearSupplier),
)

function openBatchSource() {
  if (!editablePickedRows.value.length) {
    ElMessage.warning('选中的行当前都不能修改')
    return
  }
  batchSourceForm.source = ''
  batchSourceForm.supplierId = null
  batchSourceForm.supplierName = null
  batchSourceForm.clearSupplier = false
  batchSourceGuard.markSaved()
  batchSourceVisible.value = true
}

async function confirmBatchSource() {
  if (!batchSourceReady.value || batchSourceSaving.value) return
  const d = detail.value
  const read = loadedPackRead
  const todo = editablePickedRows.value
  const skipped = skippedPickedCount.value
  if (!d || !todo.length) return

  const nextSource = batchSourceForm.source || null
  const clearSupplier = batchSourceForm.clearSupplier
  const nextSupplierId = clearSupplier ? null : batchSourceForm.supplierId
  const nextSupplierName = clearSupplier ? null : batchSourceForm.supplierName
  const supplierChanged = clearSupplier || Boolean(nextSupplierId)

  batchSourceSaving.value = true
  try {
    const needPriceRows: BomItem[] = []
    for (const row of todo) {
      if (nextSource) row.source = nextSource
      if (supplierChanged) {
        row.supplierId = nextSupplierId
        row.supplierName = nextSupplierName
      }
      if (row.skus.length && (supplierChanged || (nextSource === 'PURCHASE' && row.refPrice == null))) {
        needPriceRows.push(row)
      }
    }

    let priceFetchFailed = false
    if (needPriceRows.length && read?.current()) {
      try {
        const defaults = await read.run(() =>
          techPackApi.bomDefaults(
            d.id,
            needPriceRows.map((row) => ({
              materialId: row.materialId,
              supplierId: row.supplierId,
              skuIds: [...new Set(row.skus.map((k) => k.materialSkuId))],
            })),
          ),
        )
        if (read.current()) {
          defaults.forEach((def, i) => {
            const row = needPriceRows[i]
            if (!row || !def) return
            if (row.supplierId === def.supplierId && def.supplierName) row.supplierName = def.supplierName
            Object.assign(row, {
              refPrice: def.refPrice,
              priceSourceId: def.priceSourceId,
              priceTaxIncluded: def.priceTaxIncluded,
              priceFreightIncluded: def.priceFreightIncluded,
            })
            const prices = new Map((def.skuPrices ?? []).map((p) => [p.materialSkuId, p.refPrice]))
            row.skus.forEach((k) => (k.refPrice = prices.get(k.materialSkuId) ?? null))
          })
        }
      } catch {
        priceFetchFailed = true
      }
    }

    batchSourceGuard.markSaved()
    batchSourceVisible.value = false
    clearBomSelection()
    void flashRows(todo.map((r) => r.id))
    const parts = [`已改 ${todo.length} 行`]
    if (skipped) parts.push(`跳过 ${skipped} 行`)
    if (priceFetchFailed) parts.push('单价没取到，原来的单价没动')
    ElMessage.success(`${parts.join('，')}，点「保存」后生效`)
  } finally {
    batchSourceSaving.value = false
  }
}

async function batchDeleteBom() {
  const todo = editablePickedRows.value
  const skipped = skippedPickedCount.value
  if (!todo.length) {
    ElMessage.warning('选中的行当前都不能删除')
    return
  }
  try {
    await ElMessageBox.confirm(
      `删掉这 ${todo.length} 行物料，点「保存」后生效${skipped ? `；另外 ${skipped} 行不归你填，不删` : ''}。`,
      `删除 ${todo.length} 行`,
      {
        confirmButtonText: '删除',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
      },
    )
  } catch {
    return
  }
  const removeSet = new Set(todo)
  draft.bomItems = draft.bomItems.filter((item) => !removeSet.has(item))
  if (editingCell.value && todo.some((r) => r.id === editingCell.value?.rowId)) editingCell.value = null
  clearBomSelection()
  ElMessage.success(`已删除 ${todo.length} 行${skipped ? `，跳过 ${skipped} 行` : ''}，点「保存」后生效`)
}


// ---------- 物料清单 ----------
const bomDialogVisible = ref(false)
const copyDialogVisible = ref(false)
const editingBomIdx = ref<number | null>(null)
/** 加一行是从哪一块点的（改一行时是 null） */
const addingBomOwner = ref<BomOwner | null>(null)
const editingBomRow = computed(() => (editingBomIdx.value != null ? (draft.bomItems[editingBomIdx.value] ?? null) : null))
const skuPicking = ref(false)
/** 选料弹窗底部的"部位"（RFC 024 §5）：选了，这次勾的物料都填它；每次打开弹窗清空 */
const pickPart = ref('')
function openMaterialPick() {
  pickPart.value = ''
  skuPicking.value = true
}
const importer = ref<InstanceType<typeof BomImportDialog>>()
/** 选料弹窗里标"已加"的物料（同一块料能用在几个部位，照样能再勾） */
const bomMaterialIds = computed(() => [...new Set(draft.bomItems.map((b) => b.materialId))])

/** 物料的启用 SKU，款色列和"规格"格子的弹层用；按物料缓存，选料时带回来的直接放进来 */
const materialSkuCache = new Map<string, Promise<MaterialGroupPickSku[]>>()
const materialSkuMap = reactive<Record<string, MaterialGroupPickSku[]>>({})
function materialSkusOf(materialId: string): Promise<MaterialGroupPickSku[]> {
  let hit = materialSkuCache.get(materialId)
  if (!hit) {
    hit = materialApi.get(materialId).then((d) => {
      materialSkuMap[materialId] = d.skus
      return d.skus
    })
    hit.catch(() => materialSkuCache.delete(materialId))
    materialSkuCache.set(materialId, hit)
  }
  return hit
}

/** 在款色列或规格列换了配料：换进行里，再问一次单价（和"改这一行"里换 SKU 一样，只覆盖单价那几项） */
async function onBomSkus(row: BomItem, skus: BomSku[]) {
  row.skus = skus
  const d = detail.value
  const read = loadedPackRead
  if (!d || !read?.current() || !skus.length) return
  try {
    const skuIds = [...new Set(skus.map((k) => k.materialSkuId))]
    const [def] = await read.run(() => techPackApi.bomDefaults(d.id, [{ materialId: row.materialId, supplierId: row.supplierId, skuIds }]))
    if (!def || !read.current()) return
    Object.assign(row, { refPrice: def.refPrice, priceSourceId: def.priceSourceId, priceTaxIncluded: def.priceTaxIncluded, priceFreightIncluded: def.priceFreightIncluded })
    const prices = new Map((def.skuPrices ?? []).map((p) => [p.materialSkuId, p.refPrice]))
    row.skus.forEach((k) => (k.refPrice = prices.get(k.materialSkuId) ?? null))
  } catch {
    // 单价取不到不影响配料，保存时后端会再算
  }
}

/** 规格列 / 款色列换配料（RFC 030 §2、RFC 031 §1）：更新配料方式和配料列表，重取单价并闪一下该行 */
function onBomSpecChange(row: BomItem, patch: { skuMode: BomSkuMode; skus: BomSku[] }) {
  row.skuMode = patch.skuMode
  void onBomSkus(row, patch.skus)
  void flashRows([row.id])
}
/** 新加的行还没有 id：给一个负数当 row-key，保存时不发 id */
let tempId = 0

function bomEmptyText(owner: BomOwner, canEdit: boolean): string {
  if (owner === 'DEV') return canEdit ? '还没有主料和工艺：点「从物料库选」或下方「+ 加一行」' : '这一版没有主料和工艺'
  return canEdit ? '还没有辅料：点「从物料库选」或下方「+ 加一行」' : '还没有辅料，由生产填'
}

function openEditBom(idx: number) {
  editingBomIdx.value = idx
  addingBomOwner.value = null
  bomDialogVisible.value = true
}

/** 每块下面的"+ 加一行"：和"改这一行"同一个对话框，选物料只列这一块的类型 */
function openAddBom(owner: BomOwner) {
  editingBomIdx.value = null
  addingBomOwner.value = owner
  bomDialogVisible.value = true
}

function colorOf(colorId: string | null) {
  return detail.value?.colors.find((c) => c.id === colorId)
}

/** 对话框改好的一行换进表格 */
function onSaveBomRow(saved: BomDraftRow) {
  const old = editingBomIdx.value != null ? draft.bomItems[editingBomIdx.value] : undefined
  const row: BomItem = {
    id: old?.materialId === saved.materialId ? old.id : String(--tempId),
    seq: 0,
    part: saved.part,
    materialId: saved.materialId,
    materialCode: saved.materialCode,
    materialName: saved.materialName,
    materialType: saved.materialType,
    materialStatus: old?.materialId === saved.materialId ? old.materialStatus : 1,
    skuMode: saved.skuMode,
    usageMode: saved.usageMode,
    usageQty: saved.usageQty,
    sizeUsages: saved.sizeUsages,
    unit: saved.unit,
    lossPct: saved.lossPct,
    source: saved.source,
    supplierId: saved.supplierId,
    supplierName: saved.supplierName,
    refPrice: saved.refPrice,
    priceSourceId: saved.priceSourceId,
    priceTaxIncluded: saved.priceTaxIncluded,
    priceFreightIncluded: saved.priceFreightIncluded,
    remark: saved.remark,
    skus: saved.skus.map((sk) => {
      const color = colorOf(sk.colorId)
      const info = saved.skuInfo[sk.materialSkuId]
      const oldSku = old?.skus.find((s) => s.materialSkuId === sk.materialSkuId)
      return {
        colorId: sk.colorId,
        colorCode: color?.code ?? null,
        colorName: color?.name ?? null,
        colorHex: color?.hex ?? null,
        sizeCode: sk.sizeCode,
        materialSkuId: sk.materialSkuId,
        skuCode: info?.code ?? oldSku?.skuCode ?? `#${sk.materialSkuId}`,
        skuColorId: info ? info.colorId : (oldSku?.skuColorId ?? null),
        skuColorName: info ? info.colorName : (oldSku?.skuColorName ?? null),
        skuColorHex: info ? info.colorHex : (oldSku?.skuColorHex ?? null),
        skuSpec: info ? info.spec : (oldSku?.skuSpec ?? null),
        skuStatus: info ? (info.status === 0 ? 0 : 1) : (oldSku?.skuStatus ?? 1),
        refPrice: sk.refPrice,
        image: oldSku?.image ? cloneData(oldSku.image) : null,
      }
    }),
    unitCost: null,
    image: old?.image ?? null,
  }
  if (editingBomIdx.value != null) draft.bomItems.splice(editingBomIdx.value, 1, row)
  else {
    draft.bomItems.push(row)
    void flashRows([row.id], true)
  }
}

/**
 * 从物料库一次勾几种物料加进来（01 §4.4，RFC 023 §15）：一种物料一行。只有一个启用 SKU、或者 SKU 不分颜色的配料方式"固定"
 * （一个 SKU 就配上，几个规格的空着在"物料颜色"里挑）；有几个颜色的"随款色"，和款色同色的配上，配不上的空着标红。
 * 加完一起问一次默认值；弹窗底部选了部位的都填它（RFC 024 §5），没选的空着在表里选
 */
async function onPickMaterials(rows: PickedRows, partOverride?: string) {
  const d = detail.value
  const read = loadedPackRead
  if (!d || !read?.current()) return
  const initialPart = partOverride !== undefined ? partOverride : pickPart.value
  const added: BomItem[] = []
  for (const m of rows as MaterialGroupPickRow[]) {
    materialSkuCache.set(m.materialId, Promise.resolve(m.skus))
    materialSkuMap[m.materialId] = m.skus
    const colored = new Set(m.skus.map((k) => k.colorId).filter(Boolean))
    const fixed = colored.size <= 1
    const toSku = (k: MaterialGroupPickSku, colorId: string | null): BomSku => {
      const color = colorOf(colorId)
      return {
        colorId,
        colorCode: color?.code ?? null,
        colorName: color?.name ?? null,
        colorHex: color?.hex ?? null,
        sizeCode: null,
        materialSkuId: k.id,
        skuCode: k.code,
        skuColorId: k.colorId,
        skuColorName: k.colorName,
        skuColorHex: k.colorHex,
        skuSpec: k.spec,
        skuStatus: 1,
        refPrice: null,
        image: m.image,
      }
    }
    const skus = fixed
      ? (m.skus.length === 1 ? [toSku(m.skus[0]!, null)] : [])
      : d.colors.flatMap((c) => {
          const hit = m.skus.find((k) => k.colorId === c.id)
          return hit ? [toSku(hit, c.id)] : []
        })
    added.push({
      id: String(--tempId),
      seq: 0,
      part: initialPart,
      materialId: m.materialId,
      materialCode: m.code,
      materialName: m.name,
      materialType: m.materialType,
      materialStatus: 1,
      skuMode: fixed ? 'FIXED' : 'BY_COLOR',
      usageMode: 'UNIFORM',
      usageQty: null,
      sizeUsages: {},
      unit: m.unit,
      lossPct: 0,
      source: 'PURCHASE',
      supplierId: null,
      supplierName: null,
      refPrice: m.refPrice ?? null,
      priceSourceId: null,
      priceTaxIncluded: true,
      priceFreightIncluded: true,
      remark: null,
      skus,
      unitCost: null,
      image: m.image,
    })
  }
  draft.bomItems.push(...added)
  void flashRows(added.map((b) => b.id))
  try {
    const defaults = await read.run(() => techPackApi.bomDefaults(
      d.id,
      added.map((b) => ({ materialId: b.materialId, supplierId: null, skuIds: [...new Set(b.skus.map((s) => s.materialSkuId))] })),
    ))
    if (!read.current()) return
    // 加行：整套带默认值（01 §3.9）
    defaults.forEach((def, i) => {
      const row = draft.bomItems.find((b) => b.id === added[i]?.id)
      if (!row) return
      const prices = new Map((def.skuPrices ?? []).map((p) => [p.materialSkuId, p.refPrice]))
      Object.assign(row, {
        unit: def.unit,
        supplierId: def.supplierId,
        supplierName: def.supplierName,
        lossPct: def.lossPct,
        source: def.source,
        refPrice: def.refPrice,
        priceSourceId: def.priceSourceId,
        priceTaxIncluded: def.priceTaxIncluded,
        priceFreightIncluded: def.priceFreightIncluded,
      })
      row.skus.forEach((s) => (s.refPrice = prices.get(s.materialSkuId) ?? null))
    })
  } catch {
    if (!read.current()) return
    // 取不到默认值也留着这几行，单价、供应商可以自己填
  }
  const unmatched = added.filter((b) => !b.skus.length || (b.skuMode === 'BY_COLOR' && b.skus.length < d.colors.length)).length
  ElMessage.success(`加了 ${added.length} 行，选好部位、填上用量${unmatched ? `；${unmatched} 行有没配上的颜色，点表里「没配」挑` : ''}`)
}

/** 从别的款复制物料（RFC 030 §5）：按当前款颜色/尺码对齐后追加，再重取当前款单价（取不到留原价） */
async function onCopyFromPack(payload: { styleId: string; styleCode: string; styleName: string; rows: BomItem[] }) {
  const d = detail.value
  const read = loadedPackRead
  if (!d || !read?.current() || !payload.rows.length) return
  const copied = copyRowsFromPack(payload.rows, { colors: d.colors, sizes: d.sizes }, () => String(--tempId))
  draft.bomItems.push(...copied.rows)
  void flashRows(copied.rows.map((r) => r.id), true)
  try {
    const defaults = await read.run(() =>
      techPackApi.bomDefaults(
        d.id,
        copied.rows.map((b) => ({
          materialId: b.materialId,
          supplierId: b.supplierId,
          skuIds: [...new Set(b.skus.map((s) => s.materialSkuId))],
        })),
      ),
    )
    if (!read.current()) return
    defaults.forEach((def, i) => {
      const row = draft.bomItems.find((b) => b.id === copied.rows[i]?.id)
      if (!row || !def) return
      const prices = new Map((def.skuPrices ?? []).map((p) => [p.materialSkuId, p.refPrice]))
      if (def.refPrice != null) {
        Object.assign(row, {
          refPrice: def.refPrice,
          priceSourceId: def.priceSourceId,
          priceTaxIncluded: def.priceTaxIncluded,
          priceFreightIncluded: def.priceFreightIncluded,
        })
      }
      row.skus.forEach((sk) => {
        if (prices.has(sk.materialSkuId)) sk.refPrice = prices.get(sk.materialSkuId)!
        else if (def.refPrice != null) sk.refPrice = null
      })
    })
  } catch {
    if (!read.current()) return
    // 取不到当前款现价时保留来源版本的单价
  }
  const suffix = copied.unmatchedColorRows ? `；${copied.unmatchedColorRows} 行有款色没对上，点表里「没配」挑` : ''
  ElMessage.success(`从 ${payload.styleCode} 带过来 ${copied.rows.length} 行${suffix}`)
}

/**
 * 从 BOM 表导入的行加进表单（01 §4.5）：替换或者接在后面；加工费、运费填进核价（核价加载了才填）；导入的表挂到工艺单页签。
 * 只改了页面上的表单，点"保存"才存
 */
async function onImport(payload: BomImportApply) {
  const rows: BomItem[] = buildImportedBomRows(payload.items, () => String(--tempId))
  // 替换只换自己能填的那块，另一块的行留着（RFC 012 §3.2）
  if (payload.mode === 'replace') draft.bomItems = [...draft.bomItems.filter((b) => !canFillBom(bomOwnerOf(b.materialType))), ...rows]
  else draft.bomItems.push(...rows)
  const notes: string[] = [`加了 ${rows.length} 行`]
  const d = detail.value
  if (canSeeCost.value && (payload.laborPrice != null || payload.fees.length)) {
    if (d && costDraftPackId.value === d.id) {
      if (payload.laborPrice != null && draft.laborPrice !== payload.laborPrice) {
        let take = draft.laborPrice == null
        if (!take) {
          take = await ElMessageBox.confirm(`核价的加工费现在是 ${formatMoney(draft.laborPrice)}，表里是 ${formatMoney(payload.laborPrice)}。`, '加工费', {
            confirmButtonText: '换成表里的', cancelButtonText: '不换',
          }).then(() => true, () => false)
        }
        if (take) {
          draft.laborPrice = payload.laborPrice
          // 鞋类 BOM：冲裁、针车、成型几块合成的加工费，明细写进加工费备注（备注本来有字就不动）
          if (payload.laborNote && !draft.laborNote.trim()) draft.laborNote = payload.laborNote
          notes.push('加工费填进了核价')
        }
      }
      for (const fee of payload.fees) {
        const hit = draft.costItems.find((i) => i.name.trim() === fee.name)
        if (hit) hit.amount = fee.amount
        else draft.costItems.push({ name: fee.name, amount: fee.amount, remark: '从 BOM 表导入' })
      }
      if (payload.fees.length) notes.push(`${payload.fees.map((f) => f.name).join('、')}加进了其他费用`)
    } else {
      notes.push('核价没加载，表里的加工费、运费没带上')
    }
  }
  for (const f of payload.files) draft.files.push({ category: 'BOM_SOURCE', ...f })
  ElMessage.success(`${notes.join('；')}。点「保存」才存`)
}

/** 用量一格：统一的一个数，分码的"2.1–2.5" */
function usageText(b: BomItem): string {
  if (b.usageMode === 'UNIFORM') return b.usageQty == null ? '—' : formatPrice(b.usageQty)
  const values = Object.values(b.sizeUsages).filter((v) => v != null)
  if (!values.length) return '—'
  const min = Math.min(...values)
  const max = Math.max(...values)
  return min === max ? formatPrice(min) : `${formatPrice(min)}–${formatPrice(max)}`
}

function bySizeUsageTitle(b: BomItem, canEdit: boolean): string {
  const range = usageText(b)
  const u = units.labelOf(b.unit)
  const detailText = range === '—' ? '未填' : `${range}${u ? ` ${u}` : ''}`
  return canEdit ? `分码用量：${detailText}，点开改` : `分码用量：${detailText}`
}

function rowDisplayPriceText(b: BomItem): string {
  const d = detail.value
  const price = displayRefPrice(b, d?.colors[0]?.id ?? null, d?.baseSize ?? '')
  return price == null ? '—' : formatPrice(price)
}

/** 规格格底下要标红的提示（RFC 031 §1）：款色没配直接在款色格里写"没配"，这里只留物料停用、尺码没配料、分码没填用量、停用的 SKU */
function bomProblems(b: BomItem): string[] {
  const d = detail.value
  if (!d) return []
  const out: string[] = []
  if (b.materialStatus === 0) out.push('物料已停用')
  if (b.skuMode === 'FIXED' && !b.skus.length && !d.colors.length) out.push('没配料')
  if (b.skuMode === 'BY_SIZE') {
    const missing = d.sizes.filter((sz) => !b.skus.some((s) => s.sizeCode === sz))
    if (missing.length) out.push(`${missing.join('、')} 没配料`)
  }
  if (b.usageMode === 'BY_SIZE') {
    const missing = d.sizes.filter((size) => b.sizeUsages[size] == null)
    if (missing.length) out.push(`${missing.join('、')} 未填用量`)
  }
  if (b.skus.some((s) => s.skuStatus === 0)) out.push('有停用的 SKU')
  return out
}

/** 单件成本：与后端 CostCalculator 相同的精确十进制算法（每行 HALF_UP 到分） */
function unitCostOf(b: BomItem): number | null {
  const d = detail.value
  if (!d) return b.unitCost ?? null
  const cents = rowCostCents(b, d.colors[0]?.id ?? null, d.baseSize)
  return cents == null ? null : centsToYuan(cents)
}

/** "按颜色"视图（01 §4.4）：这个颜色实际要用的每个物料 SKU 和各码用量，一个 SKU 一行（随尺码的按码拆开） */
interface ColorViewRow {
  key: string
  item: BomItem
  sku: BomSku | null
  usages: Record<string, number | null>
}
const colorViewRows = computed<ColorViewRow[]>(() => {
  const d = detail.value
  const colorId = viewColorId.value
  if (!d || colorId == null) return []
  const rows: ColorViewRow[] = []
  draft.bomItems.forEach((item, idx) => {
    const bySku = new Map<string, ColorViewRow>()
    for (const size of d.sizes) {
      const sku = item.skus.find((s) => (s.colorId == null || s.colorId === colorId) && (s.sizeCode == null || s.sizeCode === size))
      if (!sku) continue
      const row = bySku.get(sku.materialSkuId) ?? { key: `${idx}-${sku.materialSkuId}`, item, sku, usages: {} }
      row.usages[size] = item.usageMode === 'UNIFORM' ? item.usageQty : (item.sizeUsages[size] ?? null)
      bySku.set(sku.materialSkuId, row)
    }
    if (bySku.size) rows.push(...bySku.values())
    else rows.push({ key: `${idx}-none`, item, sku: null, usages: {} })
  })
  return rows
})

// ---------- 核价（按上次保存的算，01 §6） ----------
async function onCostColorChange(colorId: string | undefined) {
  if (detail.value) await loadCost(detail.value.id, colorId)
}

function addOtherCost() {
  draft.costItems.push({ name: '', amount: 0, remark: '' })
}

const costBlocks = computed(() =>
  costData.value
    ? [
        { title: '面料', rows: costData.value.fabricRows, sum: costData.value.summary.fabric },
        { title: '辅料', rows: costData.value.trimRows, sum: costData.value.summary.trim },
      ]
    : [],
)

/** 不计入的行写为什么（厂购含在加工价里、客供客户出） */
const notCountedText = (row: CostRow) => (row.source === 'FACTORY' ? '含在加工价里' : '客户出')

/** 工艺单页签上的个数：尺寸表的部位数（01 §4.3） */
const craftPartCount = computed(() => draft.craft.sizeChart.filter((r) => r.part.trim()).length)

// ---------- 操作记录 ----------
const loadLogs = () => techPackApi.logs(activePackId.value!)
const LOG_STATUSES = Object.fromEntries(Object.entries(PACK_STATUS).map(([k, v]) => [k, v.label]))

/** 版本条上的字："V2 生效中""V3 草稿""V1 已作废" */
const PILL_STATUS: Record<TechPackBrief['status'], string> = { DRAFT: '草稿', EFFECTIVE: '生效中', VOIDED: '已作废' }
</script>

<template>
  <div ref="tpRoot" v-loading="loading" class="tp-wrap">
    <BlankState v-if="overview && !overview.packs.length" title="还没有资料包：生产 BOM 生效后才能下订单">
      <el-button v-if="canCreate" type="primary" @click="createPack">建生产 BOM</el-button>
    </BlankState>

    <template v-else-if="overview">
      <!-- 版本条 -->
      <div class="ver-bar">
        <div class="ver-pills" role="tablist">
          <button
            v-for="p in overview.packs"
            :key="p.id"
            :data-testid="`techpack-version-${p.id}`"
            :disabled="saving"
            type="button"
            role="tab"
            class="ver-pill"
            :class="{ active: p.id === activePackId, voided: p.status === 'VOIDED' }"
            :aria-selected="p.id === activePackId"
            @click="switchPack(p.id)"
          >
            {{ packName(p) }} <span class="dim">{{ PILL_STATUS[p.status] }}</span>
          </button>
        </div>
        <div class="ver-acts">
          <template v-if="detail">
            <el-button v-if="can('remove')" size="small" @click="removeDraft">删除草稿</el-button>
            <el-button v-if="can('revise')" size="small" @click="revisePack">修订</el-button>
            <el-button v-if="editable" size="small" :loading="saving" :disabled="!guard.dirty.value" @click="saveDraft()">保存</el-button>
            <el-button v-if="can('publish')" size="small" type="primary" :loading="saving" @click="publishPack">生效</el-button>
          </template>
        </div>
      </div>

      <el-alert v-if="loadError" :title="loadError" type="error" :closable="false"><el-button v-if="activePackId" @click="loadPack(activePackId)">重试</el-button></el-alert>
      <template v-if="detail">
        <el-alert v-if="costState === 'error'" data-testid="cost-load-error" title="核价加载失败；其他页签仍可保存，已保存成本会保留" type="warning" :closable="false">
          <el-button size="small" @click="loadCost(detail.id, costColorId)">重试核价</el-button>
        </el-alert>
        <!-- 版本信息 -->
        <div class="pack-meta">
          <StatusTag :tone="PACK_STATUS[detail.status].tone">{{ PACK_STATUS[detail.status].label }}</StatusTag>
          <span v-if="detail.publishTime" class="dim">{{ detail.publishByName }} {{ formatDateTime(detail.publishTime) }} 生效</span>
          <!-- 保存后的单件成本。物料清单页签不写：那一页顶上的成本卡按没保存的草稿算，两个数会对不上（RFC 031 §3） -->
          <span v-if="canSeeCost && detail.unitCost != null && subTab !== 'bom'" class="num">单件成本 <strong>¥{{ formatMoney(detail.unitCost) }}</strong></span>
          <label class="inline-field">
            <span class="dim">排版利用率 %</span>
            <el-input-number v-if="editable" v-model="draft.utilPct" size="small" :min="0" :max="100" :precision="1" :controls="false" />
            <span v-else class="num">{{ draft.utilPct == null ? '—' : formatQty(draft.utilPct) }}</span>
          </label>
          <el-input
            v-if="editable"
            v-model="draft.versionNote"
            :disabled="saving"
            size="small"
            maxlength="200"
            class="note-input"
            :placeholder="detail.version > 1 ? '本版说明（V2 起必填）：这版改了什么' : '本版说明（选填）'"
          />
          <span v-else-if="activeBrief?.versionNote" class="dim">说明：{{ activeBrief.versionNote }}</span>
        </div>

        <div v-if="publishCheck && blockingProblems.length" class="publish-check" data-testid="publish-check">
          <div class="pc-head">
            <strong>生效前还差 {{ blockingProblems.length }} 处</strong>
            <span v-if="guard.dirty.value" class="dim">按上次保存的内容查的，改了的保存后再查</span>
            <span v-else class="dim">点那一条跳过去</span>
          </div>
          <ul class="pc-list">
            <li v-for="(p, i) in shownBlocking" :key="`b-${i}`">
              <button v-if="canJumpProblem(p)" type="button" class="link-btn" @click="gotoProblem(p)">{{ problemText(p) }}</button>
              <span v-else>{{ problemText(p) }}</span>
            </li>
          </ul>
          <button v-if="blockingProblems.length > PROBLEMS_SHOWN" type="button" class="link-btn pc-more" @click="showAllProblems = !showAllProblems">
            {{ showAllProblems ? '收起' : `还有 ${blockingProblems.length - PROBLEMS_SHOWN} 处，展开` }}
          </button>

          <div v-if="reminderProblems.length" class="pc-rem-sub">
            <div class="pc-head">
              <strong>另外 {{ reminderProblems.length }} 条提醒，不影响生效</strong>
            </div>
            <ul class="pc-list">
              <li v-for="(p, i) in shownReminders" :key="`r-${i}`">
                <button v-if="canJumpProblem(p)" type="button" class="link-btn" @click="gotoProblem(p)">{{ problemText(p) }}</button>
                <span v-else>{{ problemText(p) }}</span>
              </li>
            </ul>
            <button v-if="reminderProblems.length > PROBLEMS_SHOWN" type="button" class="link-btn pc-more" @click="showAllReminders = !showAllReminders">
              {{ showAllReminders ? '收起' : `还有 ${reminderProblems.length - PROBLEMS_SHOWN} 条，展开` }}
            </button>
          </div>
        </div>
        <template v-else-if="publishCheck">
          <p class="publish-ok" data-testid="publish-ok">生效前检查都过了<template v-if="guard.dirty.value">（按上次保存的内容）</template></p>
          <div v-if="reminderProblems.length" class="publish-reminders" data-testid="publish-reminders">
            <div class="pc-head">
              <strong>另外 {{ reminderProblems.length }} 条提醒，不影响生效</strong>
              <span v-if="guard.dirty.value" class="dim">按上次保存的内容查的，改了的保存后再查</span>
              <span v-else class="dim">点那一条跳过去</span>
            </div>
            <ul class="pc-list">
              <li v-for="(p, i) in shownReminders" :key="`r-${i}`">
                <button v-if="canJumpProblem(p)" type="button" class="link-btn" @click="gotoProblem(p)">{{ problemText(p) }}</button>
                <span v-else>{{ problemText(p) }}</span>
              </li>
            </ul>
            <button v-if="reminderProblems.length > PROBLEMS_SHOWN" type="button" class="link-btn pc-more" @click="showAllReminders = !showAllReminders">
              {{ showAllReminders ? '收起' : `还有 ${reminderProblems.length - PROBLEMS_SHOWN} 条，展开` }}
            </button>
          </div>
        </template>

        <el-tabs v-model="subTab" :inert="saving || loading">
          <!-- 物料清单 -->
          <el-tab-pane :label="`物料清单（${draft.bomItems.length}）`" name="bom">
            <BomCostCard
              v-if="canSeeCost"
              :summary="bomCost"
              :base-size="detail.baseSize"
              :first-color-name="detail.colors[0]?.name ?? null"
              @open-cost="subTab = 'cost'"
            />

            <div class="sub-toolbar">
              <template v-if="editable && canFillBomAny">
                <el-button type="primary" size="small" icon="Plus" @click="openMaterialPick">从物料库选</el-button>
                <el-button size="small" icon="CopyDocument" @click="copyDialogVisible = true">从别的款复制</el-button>
                <el-button size="small" icon="Upload" @click="importer?.open()">从 BOM 表导入</el-button>
              </template>
              <el-segmented v-model="bomView" size="small" :options="[{ label: '物料清单', value: 'bom' }, { label: '按颜色', value: 'color' }]" />
              <el-select v-if="bomView === 'color'" v-model="viewColorId" size="small" filterable class="color-sel">
                <el-option v-for="c in detail.colors" :key="c.id" :label="`${c.code} ${c.name}`" :value="c.id" />
              </el-select>
            </div>

            <aside data-testid="bom-inspector" class="bom-inspector" aria-label="主图与物料查看">
              <div class="bom-style-image">
                <el-image v-if="styleImage" :src="styleImage.thumbUrl || styleImage.url" :preview-src-list="[styleImage.url]" preview-teleported fit="contain" />
                <span v-else class="dim">暂无主图</span>
                <small>{{ detail.styleCode }} {{ detail.styleName }} · 当前款式主图</small>
              </div>
              <div v-if="inspectedBom" data-testid="bom-row-card" class="bom-row-card" tabindex="0">
                <strong>{{ inspectedBom.materialCode }} {{ inspectedBom.materialName }}</strong>
                <p class="dim">{{ bomParts.labelOf(inspectedBom.part) }} · {{ inspectedBom.supplierName || '未指定供应商' }}</p>
                <div v-for="sk in inspectedSkus" :key="`${sk.materialSkuId}-${sk.colorId}-${sk.sizeCode}`" class="bom-card-sku">
                  <el-image v-if="sk.image || inspectedBom.image" :src="(sk.image || inspectedBom.image)!.url" :preview-src-list="[(sk.image || inspectedBom.image)!.url]" preview-teleported fit="contain" />
                  <span v-else class="dim">暂无物料图</span>
                  <span>{{ sk.skuCode }} · {{ [sk.skuColorName, sk.skuSpec].filter(Boolean).join(' / ') || '默认规格' }}<small v-if="sk.skuStatus === 0" class="danger">已停用</small></span>
                </div>
                <p v-if="!inspectedSkus.length" class="danger">当前颜色还没有配料</p>
                <p v-for="problem in bomProblems(inspectedBom)" :key="problem" class="danger">{{ problem }}</p>
              </div>
              <span v-else class="dim">悬停、聚焦或点击物料编码查看料卡</span>
            </aside>

            <template v-if="bomView === 'bom'">
            <section v-for="blk in bomBlocks" :key="blk.owner" class="bom-block" :data-testid="`bom-block-${blk.owner}`">
            <div class="bom-block-head">
              <h4 class="bom-block-title">{{ blk.title }} <span class="dim">{{ blk.rows.length }} 行<template v-if="editable && !blk.editable"> · 你没有这一块的权限，只能看</template></span></h4>
              <span v-if="canSeeCost" class="bom-block-subtotal num" :data-testid="`bom-subtotal-${blk.owner}`">
                <span class="dim">小计</span> ¥{{ formatMoney(blk.subtotal) }}
              </span>
            </div>
            <el-table :ref="bomTableRef(blk.owner)" :data="blk.rows" row-key="id" :row-class-name="bomRowClass" :span-method="bomSpanMethod" scrollbar-always-on :empty-text="bomEmptyText(blk.owner, blk.editable)" @selection-change="bomSelected[blk.owner] = $event">
              <!-- 勾选、展开、#、部位、物料钉在左边，操作钉在右边：列多了横着滚时总看得到是哪一行（RFC 031 §3）。
                   第一列左边有 24px 页边（element.css）：勾选列 36 宽时勾选框挤出列外、贴着展开箭头（12-06 用户截图），
                   所以勾选列给 48；不能改的块没有勾选列，展开列成了第一列，也要把页边算进去 -->
              <el-table-column v-if="blk.editable" type="selection" width="48" fixed="left" />
              <el-table-column type="expand" :width="blk.editable ? 32 : 56" fixed="left">
                <template #default="{ row }">
                  <div class="expand">
                    <div class="mini-scroll">
                      <table class="mini">
                        <thead>
                          <tr><th>配到</th><th>物料 SKU</th><th v-if="canSeeCost" class="num">单独单价</th></tr>
                        </thead>
                        <tbody>
                          <tr v-for="sk in (row as BomItem).skus" :key="`${sk.colorId}-${sk.sizeCode}`">
                            <td>{{ [sk.colorName, sk.sizeCode].filter(Boolean).join(' · ') || '全部' }}</td>
                            <td :class="{ danger: sk.skuStatus === 0 }">
                              <span class="code">{{ sk.skuCode }}</span> {{ [sk.skuColorName, sk.skuSpec].filter(Boolean).join(' ') }}
                              <template v-if="sk.skuStatus === 0">（已停用，生效时会被拦）</template>
                            </td>
                            <td v-if="canSeeCost" class="num">{{ sk.refPrice == null ? '用行上的' : formatPrice(sk.refPrice) }}</td>
                          </tr>
                        </tbody>
                      </table>
                    </div>
                    <div v-if="row.usageMode === 'BY_SIZE'" class="mini-scroll">
                      <table class="mini">
                        <thead>
                          <tr><th v-for="sz in detail.sizes" :key="sz" class="num">{{ sz }}</th></tr>
                        </thead>
                        <tbody>
                          <tr><td v-for="sz in detail.sizes" :key="sz" class="num">{{ row.sizeUsages[sz] == null ? '—' : formatPrice(row.sizeUsages[sz]) }}</td></tr>
                        </tbody>
                      </table>
                    </div>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="#" width="44" class-name="num" fixed="left">
                <template #default="{ $index }">{{ bomStart(blk.owner) + $index + 1 }}</template>
              </el-table-column>
              <el-table-column label="部位" width="110" fixed="left">
                <template #default="{ row }">
                  <BomPartSelect v-if="blk.editable" v-model="row.part" size="small" placeholder="选部位" :class="{ missing: !row.part }" />
                  <span v-else>{{ bomParts.labelOf(row.part) }}</span>
                </template>
              </el-table-column>
              <el-table-column label="物料" width="210" fixed="left">
                <template #default="{ row }">
                  <ThumbImage v-if="row.image" :src="row.image.thumbUrl" alt="" class="thumb inline" />
                  <button type="button" data-testid="bom-row" class="link-btn code" :class="{ danger: row.materialStatus === 0 }" @mouseenter="inspectedBomId = row.id" @focus="inspectedBomId = row.id" @click="inspectedBomId = row.id">{{ row.materialCode }}</button>
                  {{ row.materialName }}
                </template>
              </el-table-column>
              <el-table-column label="规格" width="180" :show-overflow-tooltip="false">
                <template #default="{ row }">
                  <BomSpecCell
                    :row="row as BomItem"
                    :sizes="detail.sizes"
                    :base-size="detail.baseSize"
                    :colors="detail.colors"
                    :editable="blk.editable"
                    :can-see-cost="canSeeCost"
                    :part-label="bomParts.labelOf((row as BomItem).part)"
                    :cached-skus="materialSkuMap[(row as BomItem).materialId]"
                    :load="materialSkusOf"
                    @change="(patch) => onBomSpecChange(row as BomItem, patch)"
                  />
                  <div v-for="p in bomProblems(row as BomItem)" :key="p" class="danger small">{{ p }}</div>
                </template>
              </el-table-column>
              <el-table-column
                v-for="c in detail.colors"
                :key="`color-${c.id}`"
                :column-key="`color-${c.id}`"
                width="104"
                align="center"
                :show-overflow-tooltip="false"
              >
                <template #header>
                  <span class="color-col-head" :title="c.code ? `${c.code} ${c.name}` : c.name">
                    <span v-if="c.hex" class="color-head-dot" :style="{ backgroundColor: c.hex }" />
                    <span class="color-col-name">{{ c.name }}</span>
                  </span>
                </template>
                <template #default="{ row }">
                  <BomColorCell
                    :row="row as BomItem"
                    :style-color="isMergedColorRow(row as BomItem) ? null : c"
                    :style-colors="detail.colors"
                    :sizes="detail.sizes"
                    :editable="blk.editable"
                    :part-label="bomParts.labelOf((row as BomItem).part)"
                    :cached-skus="materialSkuMap[(row as BomItem).materialId]"
                    :load="materialSkusOf"
                    @change="(patch) => onBomSpecChange(row as BomItem, patch)"
                  />
                </template>
              </el-table-column>
              <el-table-column label="用量" width="108" class-name="num" align="right" :show-overflow-tooltip="false">
                <template #default="{ row }">
                  <template v-if="(row as BomItem).usageMode === 'BY_SIZE'">
                    <button
                      v-if="blk.editable"
                      type="button"
                      class="cell-dialog-btn"
                      :title="bySizeUsageTitle(row as BomItem, true)"
                      @click="openEditBom(draft.bomItems.indexOf(row as BomItem))"
                    >
                      分码
                    </button>
                    <span v-else class="dim" :title="bySizeUsageTitle(row as BomItem, false)">分码</span>
                  </template>
                  <BomEditCell
                    v-else
                    :model-value="(row as BomItem).usageQty"
                    :editable="blk.editable"
                    :editing="isEditingCell(blk.owner, (row as BomItem).id, 'usage')"
                    field="usage"
                    label="用量"
                    :display-text="(row as BomItem).usageQty == null ? '' : formatPrice((row as BomItem).usageQty)"
                    :suffix="units.labelOf((row as BomItem).unit)"
                    :can-fill-down="(row as BomItem).usageQty != null"
                    @start="startEditCell(blk.owner, (row as BomItem).id, 'usage')"
                    @commit="(v, move) => commitInlineEdit(blk, row as BomItem, 'usage', v, move)"
                    @cancel="cancelEditCell"
                    @fill-down="onFillDown(blk, row as BomItem, 'usage')"
                  />
                </template>
              </el-table-column>
              <el-table-column label="损耗" width="76" class-name="num" align="right" :show-overflow-tooltip="false">
                <template #default="{ row }">
                  <BomEditCell
                    :model-value="(row as BomItem).lossPct"
                    :editable="blk.editable"
                    :editing="isEditingCell(blk.owner, (row as BomItem).id, 'loss')"
                    field="loss"
                    label="损耗"
                    :display-text="formatQty((row as BomItem).lossPct)"
                    suffix="%"
                    :can-fill-down="true"
                    @start="startEditCell(blk.owner, (row as BomItem).id, 'loss')"
                    @commit="(v, move) => commitInlineEdit(blk, row as BomItem, 'loss', v, move)"
                    @cancel="cancelEditCell"
                    @fill-down="onFillDown(blk, row as BomItem, 'loss')"
                  />
                </template>
              </el-table-column>
              <el-table-column label="来源 / 供应商" width="150">
                <template #default="{ row }">
                  {{ MATERIAL_SOURCE_LABEL[(row as BomItem).source] }}<template v-if="row.supplierName"><span class="dim"> · </span>{{ row.supplierName }}</template>
                </template>
              </el-table-column>
              <el-table-column v-if="canSeeCost" label="参考单价" width="94" class-name="num" align="right" :show-overflow-tooltip="false">
                <template #default="{ row }">
                  <template v-if="hasSkuRefPrice(row as BomItem)">
                    <button
                      v-if="blk.editable"
                      type="button"
                      class="cell-dialog-btn num"
                      title="配料有单独单价，点开改"
                      @click="openEditBom(draft.bomItems.indexOf(row as BomItem))"
                    >
                      {{ rowDisplayPriceText(row as BomItem) }}
                    </button>
                    <span v-else class="num" title="配料有单独单价">{{ rowDisplayPriceText(row as BomItem) }}</span>
                  </template>
                  <BomEditCell
                    v-else
                    :model-value="(row as BomItem).refPrice"
                    :editable="blk.editable"
                    :editing="isEditingCell(blk.owner, (row as BomItem).id, 'price')"
                    field="price"
                    label="参考单价"
                    :display-text="(row as BomItem).refPrice == null ? '' : formatPrice((row as BomItem).refPrice)"
                    :can-fill-down="(row as BomItem).refPrice != null"
                    @start="startEditCell(blk.owner, (row as BomItem).id, 'price')"
                    @commit="(v, move) => commitInlineEdit(blk, row as BomItem, 'price', v, move)"
                    @cancel="cancelEditCell"
                    @fill-down="onFillDown(blk, row as BomItem, 'price')"
                  />
                </template>
              </el-table-column>
              <el-table-column v-if="canSeeCost" label="单件成本" width="88" class-name="num" align="right">
                <template #default="{ row }">{{ unitCostOf(row as BomItem) == null ? '—' : formatMoney(unitCostOf(row as BomItem)) }}</template>
              </el-table-column>
              <el-table-column label="备注" min-width="120" :show-overflow-tooltip="false">
                <template #default="{ row }">
                  <BomEditCell
                    :model-value="(row as BomItem).remark"
                    :editable="blk.editable"
                    :editing="isEditingCell(blk.owner, (row as BomItem).id, 'remark')"
                    field="remark"
                    label="备注"
                    align="left"
                    :maxlength="255"
                    :display-text="(row as BomItem).remark ?? ''"
                    :can-fill-down="Boolean((row as BomItem).remark?.trim())"
                    @start="startEditCell(blk.owner, (row as BomItem).id, 'remark')"
                    @commit="(v, move) => commitInlineEdit(blk, row as BomItem, 'remark', v, move)"
                    @cancel="cancelEditCell"
                    @fill-down="onFillDown(blk, row as BomItem, 'remark')"
                  />
                </template>
              </el-table-column>
              <el-table-column v-if="blk.editable" label="" width="136" align="right" fixed="right" :show-overflow-tooltip="false">
                <template #default="{ row, $index }">
                  <div class="bom-row-ops" :class="{ 'is-open': openMenuRowId === (row as BomItem).id }">
                    <el-button link size="small" class="op-icon" title="复制一行" aria-label="复制一行" @click="duplicateBomRow(row as BomItem)">
                      <el-icon><CopyDocument /></el-icon>
                    </el-button>
                    <el-button link size="small" class="op-icon" title="修改" aria-label="修改" @click="openEditBom(draft.bomItems.indexOf(row as BomItem))">
                      <el-icon><Edit /></el-icon>
                    </el-button>
                    <el-button link type="danger" size="small" class="op-icon" title="删除" aria-label="删除" @click="removeBomRow(row as BomItem)">
                      <el-icon><Delete /></el-icon>
                    </el-button>
                    <el-dropdown
                      trigger="click"
                      @visible-change="(on: boolean) => (openMenuRowId = on ? (row as BomItem).id : openMenuRowId === (row as BomItem).id ? null : openMenuRowId)"
                      @command="(cmd: string) => moveBomRow(blk.rows, row as BomItem, cmd === 'up' ? -1 : 1)"
                    >
                      <el-button link size="small" class="op-icon" title="更多操作" aria-label="更多操作">
                        <el-icon><MoreFilled /></el-icon>
                      </el-button>
                      <template #dropdown>
                        <el-dropdown-menu>
                          <el-dropdown-item command="up" :disabled="$index === 0">上移</el-dropdown-item>
                          <el-dropdown-item command="down" :disabled="$index === blk.rows.length - 1">下移</el-dropdown-item>
                        </el-dropdown-menu>
                      </template>
                    </el-dropdown>
                  </div>
                </template>
              </el-table-column>
            </el-table>
            <div v-if="blk.editable" class="bom-add">
              <button type="button" class="bom-add-btn" :data-testid="`bom-add-${blk.owner}`" @click="openAddBom(blk.owner)">
                <el-icon><Plus /></el-icon>
                <span>加一行</span>
              </button>
            </div>
            </section>
            <BatchBar v-if="editable" :rows="bomPicked" unit="行" :row-name="(r: BomItem) => r.materialName" @clear="clearBomSelection">
              <el-button size="small" @click="fillBom('usage')">填用量</el-button>
              <el-button size="small" @click="fillBom('loss')">填损耗</el-button>
              <el-button size="small" @click="openBatchSource">改来源 / 供应商</el-button>
              <el-button size="small" @click="batchDeleteBom">删除</el-button>
            </BatchBar>
            </template>

            <el-table v-else :data="colorViewRows" row-key="key" max-height="420" scrollbar-always-on empty-text="还没有物料">
              <el-table-column label="部位" width="100" fixed="left">
                <template #default="{ row }">{{ bomParts.labelOf(row.item.part) }}</template>
              </el-table-column>
              <el-table-column label="物料" min-width="170" fixed="left">
                <template #default="{ row }"><button type="button" data-testid="bom-row" class="link-btn" @mouseenter="inspectedBomId = row.item.id" @focus="inspectedBomId = row.item.id" @click="inspectedBomId = row.item.id">{{ row.item.materialName }}</button></template>
              </el-table-column>
              <el-table-column label="物料 SKU" width="170">
                <template #default="{ row }">
                  <template v-if="row.sku">
                    <span class="code" :class="{ danger: row.sku.skuStatus === 0 }">{{ row.sku.skuCode }}</span>
                    {{ [row.sku.skuColorName, row.sku.skuSpec].filter(Boolean).join(' ') }}
                  </template>
                  <span v-else class="danger">这个颜色没配料</span>
                </template>
              </el-table-column>
              <el-table-column v-for="sz in detail.sizes" :key="sz" :label="sz" width="70" class-name="num" align="right">
                <template #default="{ row }">{{ row.usages[sz] == null ? '' : formatQty(row.usages[sz]) }}</template>
              </el-table-column>
              <el-table-column label="单位" width="56">
                <template #default="{ row }">{{ units.labelOf(row.item.unit) }}</template>
              </el-table-column>
              <el-table-column label="来源" width="80">
                <template #default="{ row }">{{ MATERIAL_SOURCE_LABEL[(row as ColorViewRow).item.source] }}</template>
              </el-table-column>
            </el-table>
          </el-tab-pane>

          <!-- 工艺单（RFC 033：尺寸表、工艺图、工艺说明、文件） -->
          <el-tab-pane :label="`工艺单（${craftPartCount}）`" name="files">
            <CraftTab
              ref="craftTabRef"
              v-model:craft="draft.craft"
              v-model:files="draft.files"
              :pack-id="detail.id"
              :style-id="styleId"
              :sizes="detail.sizes"
              :base-size="detail.baseSize"
              :size-group-name="sizeGroupName"
              :sku-count="skuCount"
              :status="detail.status"
              :standard-time="detail.craft?.standardTime ?? null"
              :disabled="!editable"
              :dirty="guard.dirty.value"
              :has-other-unsaved="hasOtherUnsavedChanges"
              :save-before-action="saveBeforeExport"
              :reload-after-switch-size-group="reloadAfterSwitchSizeGroup"
            />
          </el-tab-pane>

          <!-- 核价（按上次保存的算） -->
          <el-tab-pane v-if="canSeeCost" label="核价" name="cost">
            <el-alert v-if="guard.dirty.value" type="warning" :closable="false" show-icon class="mb-12" title="有没保存的修改，保存后核价才更新" />
            <p v-if="costState === 'loading'" role="status" class="dim">核价加载中，其他页签可继续编辑…</p>
            <div v-if="costData" class="cost-pane">
              <div class="sub-toolbar">
                <el-segmented v-model="draft.costMode" size="small" :disabled="!editable" :options="Object.entries(COST_MODE).map(([value, label]) => ({ label, value }))" />
                <span class="dim">颜色</span>
                <el-select v-model="costColorId" size="small" filterable class="color-sel" @change="onCostColorChange">
                  <el-option v-for="c in detail.colors" :key="c.id" :label="`${c.code} ${c.name}`" :value="c.id" />
                </el-select>
                <template v-if="draft.costMode === 'BUY'">
                  <span class="dim">成品单价</span>
                  <el-input-number
                    v-model="draft.buyPrice"
                    data-testid="cost-buy-price"
                    size="small"
                    :min="0"
                    :max="9999999999.9999"
                    :precision="4"
                    :controls="false"
                    :disabled="!editable"
                    :placeholder="costData.buyPriceDefault == null ? '' : `默认 ${formatMoney(costData.buyPriceDefault)}，取自价格档案`"
                    class="buy-input"
                  />
                </template>
                <template v-else>
                  <span class="dim">加工费</span>
                  <el-input-number
                    v-model="draft.laborPrice"
                    data-testid="cost-labor-price"
                    size="small"
                    :min="0"
                    :max="9999999999.9999"
                    :precision="4"
                    :controls="false"
                    :disabled="!editable"
                    placeholder="元/件"
                    class="buy-input"
                  />
                  <el-input
                    v-model="draft.laborNote"
                    data-testid="cost-labor-note"
                    size="small"
                    maxlength="255"
                    :disabled="!editable"
                    placeholder="备注，如：车缝 30，后整 8"
                    class="labor-note"
                  />
                </template>
              </div>

              <div v-for="blk in costBlocks" :key="blk.title" class="cost-block">
                <div class="blk-head">
                  <strong>{{ blk.title }}</strong>
                  <span class="num">¥{{ formatMoney(blk.sum) }}</span>
                </div>
                <el-table :data="blk.rows" row-key="bomItemId" :empty-text="`没有${blk.title}`">
                  <el-table-column label="部位" width="90">
                    <template #default="{ row }">{{ bomParts.labelOf(row.part) }}</template>
                  </el-table-column>
                  <el-table-column label="物料 SKU" min-width="190">
                    <template #default="{ row }">
                      {{ row.materialName }}<span v-if="row.skuCode" class="code dim"> {{ row.skuCode }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column label="用量" width="96" class-name="num" align="right">
                    <template #default="{ row }">{{ formatQty(row.usageQty) }} {{ units.labelOf(row.unit) }}</template>
                  </el-table-column>
                  <el-table-column label="损耗 %" width="66" class-name="num" align="right">
                    <template #default="{ row }">{{ formatQty(row.lossPct) }}</template>
                  </el-table-column>
                  <el-table-column v-if="canSeeCost" label="单价" width="86" class-name="num" align="right">
                    <template #default="{ row }">{{ row.price == null ? '—' : formatPrice(row.price) }}</template>
                  </el-table-column>
                  <el-table-column v-if="canSeeCost" label="单件成本" width="110" class-name="num" align="right">
                    <template #default="{ row }">
                      <template v-if="row.counted">{{ formatMoney(row.cost) }}</template>
                      <span v-else class="dim">{{ notCountedText(row as CostRow) }}</span>
                    </template>
                  </el-table-column>
                </el-table>
              </div>

              <div class="cost-block">
                <div class="blk-head">
                  <strong>加工费</strong>
                  <span class="num">¥{{ formatMoney(costData.summary.labor) }}</span>
                </div>
                <p class="blk-line">
                  <template v-if="costData.costMode === 'OUTSOURCE'">按外发：加工费{{ costData.laborPrice == null ? '（没填，按 0 算）' : '' }}{{ costData.laborNote ? `，${costData.laborNote}` : '' }}</template>
                  <template v-else>按成品采购：成品单价{{ costData.buyPrice == null ? '（没填，用价格档案的默认价）' : '' }}</template>
                </p>
                <p v-if="costData.costMode === 'OUTSOURCE' && costData.buyPriceDefault != null" class="blk-line dim">
                  成品采购参考价 ¥{{ formatMoney(costData.buyPriceDefault) }}{{ costData.defaultFactoryName ? `（${costData.defaultFactoryName}）` : '' }}，不计入
                </p>
              </div>

              <div class="cost-block">
                <div class="blk-head">
                  <strong>其他费用</strong>
                  <span class="num">¥{{ formatMoney(costData.summary.other) }}</span>
                  <span class="gap" />
                  <el-button v-if="editable" size="small" icon="Plus" @click="addOtherCost">加一项</el-button>
                </div>
                <el-table :data="draft.costItems" empty-text="没有其他费用" class="other-cost-table">
                  <el-table-column label="名称" min-width="160">
                    <template #default="{ row }">
                      <el-input v-if="editable" v-model="row.name" size="small" placeholder="如：前胸刺绣" />
                      <span v-else>{{ row.name }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column v-if="canSeeCost" label="金额（元/件）" width="120" class-name="num" align="right">
                    <template #default="{ row }">
                      <el-input-number v-if="editable" v-model="row.amount" size="small" :min="0" :precision="2" :controls="false" />
                      <span v-else>{{ formatMoney(row.amount) }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column label="备注" width="160">
                    <template #default="{ row }">
                      <el-input v-if="editable" v-model="row.remark" size="small" />
                      <span v-else>{{ row.remark || '' }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column v-if="editable" label="" width="72" align="right">
                    <template #default="{ $index }">
                      <el-button link type="danger" size="small" @click="draft.costItems.splice($index, 1)">删除</el-button>
                    </template>
                  </el-table-column>
                </el-table>
              </div>

              <div class="cost-total num">
                <span>单件成本 <strong>¥{{ formatMoney(costData.summary.total) }}</strong></span>
                <span v-if="costData.mixedBasis" class="warn-txt">单价口径不一（有的含税有的不含），照录入的数加总</span>
                <span v-if="costData.tagPrice != null">吊牌价 ¥{{ formatMoney(costData.tagPrice) }}</span>
                <span v-if="costData.ratio != null">倍率 {{ costData.ratio }}</span>
              </div>
            </div>
          </el-tab-pane>

          <el-tab-pane label="操作记录" name="logs" lazy>
            <DocLogList :key="detail.id" :load="loadLogs" :actions="TECH_PACK_LOG_ACTIONS" :statuses="LOG_STATUSES" />
          </el-tab-pane>
        </el-tabs>
      </template>
    </template>

    <BomRowDialog
      v-if="detail"
      v-model="bomDialogVisible"
      :pack-id="detail.id"
      :sizes="detail.sizes"
      :base-size="detail.baseSize"
      :colors="detail.colors"
      :editing-row="editingBomRow"
      :owner="addingBomOwner"
      @save="onSaveBomRow"
    />
    <DataPick v-model="skuPicking" kind="material" :have="bomMaterialIds" :params="bomPickParams" @pick="(rows) => onPickMaterials(rows)">
      <template #footer-extra>
        <span class="dim pick-part-label">部位</span>
        <BomPartSelect v-model="pickPart" class="pick-part" clearable placeholder="不选就在表里选" />
      </template>
    </DataPick>

    <BomCopyDialog
      v-if="detail"
      v-model="copyDialogVisible"
      :current-style-id="styleId"
      :existing-material-ids="bomMaterialIds"
      @copy="onCopyFromPack"
    />

    <BomImportDialog v-if="detail" ref="importer" :pack-id="detail.id" :existing="draft.bomItems.filter((b) => canFillBom(bomOwnerOf(b.materialType))).length" :can-see-cost="canSeeCost" :recognizable="detail.bomRecognizable" @apply="onImport" />

    <el-dialog
      v-model="batchSourceVisible"
      :title="`改来源 / 供应商（${editablePickedRows.length} 行）`"
      width="min(460px, 94vw)"
      append-to-body
      :before-close="batchSourceGuard.beforeClose"
    >
      <p class="dim batch-source-desc">
        留空的一项不改；换了供应商会重取单价。{{ skippedPickedCount ? `另外 ${skippedPickedCount} 行当前不能修改，将跳过。` : '' }}
      </p>
      <el-form label-position="top">
        <el-form-item label="物料来源（选填）">
          <el-select v-model="batchSourceForm.source" filterable clearable placeholder="不改来源" value-on-clear="" style="width: 100%">
            <el-option v-for="s in BOM_SOURCE_OPTIONS" :key="s" :label="MATERIAL_SOURCE_LABEL[s]" :value="s" />
          </el-select>
        </el-form-item>
        <el-form-item label="供应商（选填）">
          <SupplierSelect
            v-model="batchSourceForm.supplierId"
            v-model:label="batchSourceForm.supplierName"
            clearable
            :disabled="batchSourceForm.clearSupplier"
            placeholder="不改供应商"
            style="width: 100%"
          />
          <el-checkbox
            v-model="batchSourceForm.clearSupplier"
            style="margin-top: 6px"
            @change="batchSourceForm.clearSupplier && (batchSourceForm.supplierId = null, batchSourceForm.supplierName = null)"
          >
            清空供应商
          </el-checkbox>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="batchSourceVisible = false">取消</el-button>
        <el-button type="primary" :loading="batchSourceSaving" :disabled="!batchSourceReady" @click="confirmBatchSource">确定修改</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.pick-part-label {
  font-size: 13px;
}

.batch-source-desc {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.6;
}

.pick-part {
  width: 180px;
  margin-right: 8px;
}

.bom-block + .bom-block { margin-top: 20px; }
.bom-block-head { display: flex; flex-wrap: wrap; align-items: baseline; justify-content: space-between; gap: 8px; margin-bottom: 8px; }
.bom-block-title { margin: 0; font-size: 14px; font-weight: 600; }
.bom-block-title .dim { margin-left: 6px; font-weight: 400; font-size: 12.5px; }
.bom-block-subtotal { font-size: 13px; font-weight: 600; color: var(--lm-ink); }
/* 每块下面的"+ 加一行"：小的文字按钮，悬停垫浅主色底（原 BomQuickAdd 的样子） */
.bom-add { padding: 6px 0 2px; }
.bom-add-btn {
  display: inline-flex;
  gap: 5px;
  align-items: center;
  height: 28px;
  padding: 0 10px;
  font: inherit;
  font-size: 12.5px;
  color: var(--lm-muted);
  cursor: pointer;
  background: none;
  border: 0;
  border-radius: var(--lm-radius-sm);
  transition: color 0.12s var(--lm-ease), background 0.12s var(--lm-ease);
}
.bom-add-btn:hover { color: var(--lm-accent); background: var(--lm-accent-bg); }
.bom-block-subtotal .dim { margin-right: 4px; font-weight: 400; font-size: 12px; }
.color-col-head { display: inline-flex; align-items: center; justify-content: center; gap: 5px; max-width: 100%; min-width: 0; color: var(--lm-ink-2); }
.color-head-dot { flex: none; box-sizing: border-box; width: 10px; height: 10px; border: 1px solid var(--lm-line); border-radius: 50%; }
.color-col-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.cell-dialog-btn { padding: 0; font: inherit; color: var(--lm-accent); cursor: pointer; background: none; border: 0; border-bottom: 1px dashed var(--lm-line-strong); }
.cell-dialog-btn:hover { color: var(--lm-accent-2); }
.bom-row-ops { display: flex; align-items: center; justify-content: flex-end; gap: 2px; opacity: 0; transition: opacity 0.12s var(--lm-ease); }
:deep(.el-table__row:hover) .bom-row-ops,
:deep(.el-table__row.hover-row) .bom-row-ops,
:deep(.el-table__row:focus-within) .bom-row-ops,
.bom-row-ops.is-open { opacity: 1; }
.bom-row-ops .op-icon { width: 26px; height: 26px; padding: 0; }
.bom-row-ops :deep(.el-button.is-link:last-child) { margin-right: 0; }
.bom-row-ops :deep(.el-button + .el-button) { margin-left: 0; }
.bom-inspector { display: flex; flex-wrap: wrap; align-items: center; gap: 20px; padding: 12px; margin-bottom: 12px; border: 1px solid var(--lm-line-soft); border-radius: var(--lm-radius); }
.bom-style-image { display: flex; flex-direction: column; gap: 6px; min-width: 140px; max-width: 220px; }
.bom-style-image .el-image { width: 120px; height: 120px; }
.bom-row-card { flex: 1; min-width: 200px; }
.bom-card-sku { display: inline-flex; align-items: center; gap: 8px; padding: 6px 12px 6px 0; }
.bom-card-sku .el-image { width: 60px; height: 60px; }
.bom-card-sku small { display: block; }

.tp-wrap {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 120px;
}

.ver-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.ver-pills {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 2px;
  padding: 2px;
  background: var(--lm-sunken);
  border-radius: var(--lm-radius);
}

.ver-pill {
  padding: 4px 10px;
  font: inherit;
  font-size: 12.5px;
  color: var(--lm-ink-2);
  cursor: pointer;
  background: none;
  border: none;
  border-radius: var(--lm-radius-sm);
}

.ver-pill.active {
  color: var(--lm-ink);
  background: var(--lm-paper);
  box-shadow: var(--lm-shadow-sm);
}

.ver-pill.voided {
  color: var(--lm-faint);
}

.ver-acts {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.publish-check {
  padding: 8px 12px;
  font-size: 13px;
  color: var(--lm-pending-text);
  background: var(--lm-pending-bg);
  border: 1px solid var(--lm-pending-line);
  border-radius: var(--lm-radius);
}

.publish-check .pc-head {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  align-items: baseline;
}

.publish-check .pc-head .dim {
  color: var(--lm-ink-2);
}

.publish-check .pc-list {
  margin: 6px 0 0;
  padding-left: 18px;
  color: var(--lm-ink);
}

.publish-check .pc-list li + li {
  margin-top: 2px;
}

.publish-check .link-btn {
  text-align: left;
}

.publish-check .pc-more {
  margin-top: 4px;
}

.publish-ok {
  margin: 0;
  font-size: 12.5px;
  color: var(--lm-done-text);
}

.pc-rem-sub {
  padding-top: 8px;
  margin-top: 8px;
  color: var(--lm-ink-2);
  border-top: 1px solid var(--lm-pending-line);
}

.publish-reminders {
  padding: 8px 12px;
  font-size: 13px;
  color: var(--lm-ink-2);
  background: var(--lm-subtle);
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius);
}

.publish-reminders .pc-head {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  align-items: baseline;
}

.publish-reminders .pc-list {
  padding-left: 18px;
  margin: 6px 0 0;
  color: var(--lm-ink);
}

.publish-reminders .pc-list li + li {
  margin-top: 2px;
}

.publish-reminders .link-btn {
  text-align: left;
}

.publish-reminders .pc-more {
  margin-top: 4px;
}

:deep(.el-table__row.bom-flash > td.el-table__cell) {
  background: var(--lm-pending-bg) !important;
  transition: background 0.3s;
}

.pack-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 14px;
  padding: 8px 12px;
  font-size: 12.5px;
  background: var(--lm-subtle);
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius-sm);
}

.inline-field {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.inline-field :deep(.el-input-number) {
  width: 72px;
}

.note-input {
  flex: 1;
  min-width: 240px;
}

.link-btn {
  padding: 0;
  font: inherit;
  color: var(--lm-accent);
  cursor: pointer;
  background: none;
  border: none;
}

.link-btn:hover {
  text-decoration: underline;
}

.sub-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
  font-size: 12.5px;
}

.gap {
  flex: 1;
}

.color-sel {
  width: 150px;
}

.buy-input {
  width: 200px;
}

.labor-note {
  width: 260px;
}

.thumb {
  width: 32px;
  height: 32px;
  object-fit: cover;
  border: 1px solid var(--lm-line-soft);
  border-radius: 4px;
}

/* 物料格里编码前面的小图 */
.thumb.inline {
  width: 22px;
  height: 22px;
  margin-right: 6px;
  vertical-align: middle;
}

.missing :deep(.el-select__wrapper) {
  box-shadow: 0 0 0 1px var(--lm-pending-text) inset;
}

.danger {
  color: var(--lm-danger-text);
}

.warn-txt {
  color: var(--lm-pending-text);
}

.small {
  font-size: 11.5px;
}

:deep(.base-col) {
  background: var(--lm-accent-bg);
}

.expand {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  padding: 4px 16px 8px 56px;
}

.mini-scroll {
  max-width: 100%;
  max-height: 240px;
  overflow: auto;
}

.mini {
  font-size: 12px;
  border-collapse: separate;
  border-spacing: 0;
}

.mini th,
.mini td {
  padding: 4px 10px;
  text-align: left;
  border-bottom: 1px solid var(--lm-line-soft);
}

.mini th {
  position: sticky;
  top: 0;
  z-index: 1;
  font-weight: 500;
  color: var(--lm-muted);
  white-space: nowrap;
  background: var(--lm-paper);
}

.mini .num {
  text-align: right;
}

.mb-12 {
  margin-bottom: 12px;
}

.cost-block {
  margin-bottom: 16px;
}

.other-cost-table :deep(.el-input-number) {
  width: 100%;
  min-width: 0;
}

.blk-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 6px;
  font-size: 13px;
}

.blk-line {
  margin: 0 0 4px;
  font-size: 12.5px;
}

.cost-total {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 18px;
  padding: 10px 12px;
  font-size: 13px;
  background: var(--lm-subtle);
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius);
}

.cost-total strong {
  font-size: 16px;
}
</style>
