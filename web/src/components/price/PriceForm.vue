<script setup lang="ts">
import { useLatestRequest } from '@/composables/useLatestRequest'
import { computed, reactive, ref, shallowRef, watch } from 'vue'
import axios from 'axios'
import { ElMessage, type FormInstance, type FormItemRule } from 'element-plus'
import { priceApi } from '@/api/price'
import { materialApi } from '@/api/basic'
import type { MaterialPickRow } from '@/types/basic'
import type { StylePickRow } from '@/types/style'
import { PRICE_TYPE_LABEL, type CurrentPrice, type PriceRow, type PriceType } from '@/types/price'
import DataPick, { type PickedRows } from '@/components/DataPick.vue'
import DictSelect from '@/components/DictSelect.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import { useDict } from '@/composables/useDict'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { useUserStore } from '@/stores/user'
import { formatPrice } from '@/utils/format'
import { ApiError } from '@/utils/request'
import { recordableTypes, shortDay, skuLabel, styleLabel, today, type PriceSubject } from './price'
import { fetchAllMaterialSkus, filterSkuOptions, type MaterialSkuCursor } from './priceSku'

/**
 * 录价格 / 调价的对话框（RFC 006 §9，原型 5e-price.js 的 PriceForm）。
 * - 从哪一页打开就定住哪一项：物料页定物料（只能录物料价），供应商页定供应商，款式页定款式（只能录加工价）
 * - 调价：从现价那一行点进来，组合（供应商、物料 / SKU、款式 / 加工方式）全锁住，只改价、税、生效日期、原因
 * - SKU 不选 = 这个物料所有颜色同价（物料级）。默认不选：大多数面辅料各颜色同价，给某个颜色单独定价才选它
 * - 选好组合就去取那一天的现价：和现价同一层级（都是物料级，或都是这个 SKU）的，改价要写原因、价一样不用录；
 *   现价是物料级、这次给 SKU 单独定价的，原因可以不写（和后端 PriceServiceImpl.record 一样）
 * - 税率默认取供应商的（换供应商就换），调价时沿用那一条的
 *
 *   <PriceForm ref="form" @saved="reload" />
 *   form.value?.open({ kind: 'material', id, code, name })          录价格
 *   form.value?.open(subject, row)                                    调价（row 是现价那一行）
 *
 * 选款式时草稿也列出来（打样阶段工厂就报价，RFC 006 §3）；停用的不列，后端也拦
 */
const emit = defineEmits<{ saved: [] }>()
const user = useUserStore()
const units = useDict('unit')

const visible = ref(false)
const formRef = ref<FormInstance>()
const subject = ref<PriceSubject | null>(null)
/** 调价：现价那一行 */
const adjusting = ref<PriceRow | null>(null)
/** 这次能录哪几种（权限 + 从哪一页打开） */
const types = ref<PriceType[]>([])

const blank = () => ({
  type: 'MATERIAL' as PriceType,
  supplierId: null as string | null,
  materialId: null as string | null,
  materialSkuId: null as string | null,
  styleId: null as string | null,
  processMode: null as string | null,
  price: null as number | null,
  taxPct: null as number | null,
  taxIncluded: true,
  freightIncluded: true,
  effectiveDate: today(),
  reason: '',
  remark: '',
})
const form = reactive(blank())
const guard = useUnsavedChanges(form, visible)

/** 定住的那几项显示的名字 */
const names = reactive({ supplier: '', material: '', sku: '', style: '' })

const isMaterial = computed(() => form.type === 'MATERIAL')
const supplierFixed = computed(() => !!adjusting.value || subject.value?.kind === 'supplier')
const materialFixed = computed(() => !!adjusting.value || subject.value?.kind === 'material')
const styleFixed = computed(() => !!adjusting.value || subject.value?.kind === 'style')

function open(from: PriceSubject, row?: PriceRow) {
  const allowed = recordableTypes(from.kind, user.hasPerm)
  if (!allowed.length || (row && !allowed.includes(row.type))) {
    ElMessage.warning('请由有对应价格查看和维护权限的人员办理')
    return
  }
  Object.assign(form, blank())
  Object.assign(names, { supplier: '', material: '', sku: '', style: '' })
  subject.value = from
  adjusting.value = row ?? null
  current.value = null
  skuRequest.cancel()
  ++skuSeq
  resetSkus()
  skusLoading.value = false
  taxFor = null
  if (row) {
    types.value = [row.type]
    Object.assign(form, {
      type: row.type, supplierId: row.supplierId, materialId: row.materialId, materialSkuId: row.materialSkuId,
      styleId: row.styleId, processMode: row.processMode,
      taxPct: row.taxPct, taxIncluded: row.taxIncluded, freightIncluded: row.freightIncluded,
    })
    taxFor = row.supplierId
    names.supplier = row.supplierName ?? ''
    names.material = row.materialId ? `${row.materialCode} ${row.materialName}` : ''
    // 没有颜色、规格的 SKU，skuLabel 就是编码，不再括号里重复一遍
    const sku = skuLabel(row)
    names.sku = !row.materialSkuId ? '所有颜色同价' : row.skuCode && sku !== row.skuCode ? `${sku}（${row.skuCode}）` : sku
    names.style = row.styleId ? styleLabel(row) : ''
  } else {
    types.value = recordableTypes(from.kind, user.hasPerm)
    form.type = types.value[0] ?? 'MATERIAL'
    if (from.kind === 'supplier') {
      form.supplierId = from.id
      names.supplier = from.name
    } else if (from.kind === 'material') {
      form.materialId = from.id
      names.material = `${from.code} ${from.name}`
      void loadSkus()
    } else {
      form.styleId = from.id
      names.style = `${from.code} ${from.name}`
    }
  }
  visible.value = true
  void loadCurrent()
}

defineExpose({ open })

// ---------- 物料、SKU ----------
const picking = ref(false)
interface SkuOption {
  value: string
  label: string
  code: string
}

const skuCountFormat = new Intl.NumberFormat('zh-CN')
const formatSkuCount = (n: number) => skuCountFormat.format(n)
const toSkuOption = (row: MaterialPickRow): SkuOption => ({
  value: row.skuId,
  label: [row.colorName, row.spec].filter(Boolean).join(' · ') || row.skuCode,
  code: row.skuCode,
})

/** 这个物料启用的 SKU（从选物料的接口按 materialId 分轮并发翻页取，和 DataPick 一样只列启用的） */
const skus = shallowRef<readonly MaterialPickRow[]>([])
const skuOptions = shallowRef<SkuOption[]>([])
const skusLoading = ref(false)
const skuTotal = ref<number | null>(null)
const skuHasMore = ref(false)
const skuLoadFailed = ref(false)
const skuKeyword = ref('')
let skuCursor: MaterialSkuCursor<MaterialPickRow> | null = null
let skuSeq = 0

function resetSkus() {
  skus.value = []
  skuOptions.value = []
  skuTotal.value = null
  skuHasMore.value = false
  skuLoadFailed.value = false
  skuCursor = null
  skuKeyword.value = ''
}

function syncSkus(rows: readonly MaterialPickRow[]) {
  const prev = skuOptions.value
  if (rows.length === prev.length && skus.value.length === rows.length) return
  skus.value = rows
  skuOptions.value = rows.length === 0
    ? []
    : rows.length > prev.length
      ? [...prev, ...rows.slice(prev.length).map(toSkuOption)]
      : rows.map(toSkuOption)
}

const skuRequest = useLatestRequest()
async function loadSkus(append = false) {
  const id = form.materialId
  if (!append) {
    resetSkus()
  } else {
    skuLoadFailed.value = false
    skuHasMore.value = false
  }
  const read = skuRequest.begin()
  const mine = ++skuSeq
  if (!id) {
    skusLoading.value = false
    return
  }
  skusLoading.value = true
  try {
    const result = await fetchAllMaterialSkus(
      id,
      (params) => read.run(() => materialApi.pick(params)),
      () => read.current() && mine === skuSeq,
      {
        cursor: append ? skuCursor : null,
        onProgress(progress) {
          if (!read.current() || mine !== skuSeq) return
          skuCursor = progress
          skuTotal.value = progress.total
          syncSkus(progress.items)
        },
      },
    )
    if (!result || !read.current() || mine !== skuSeq) return
    skuCursor = result
    skuTotal.value = result.total
    skuHasMore.value = result.hasMore
    syncSkus(result.items)
  } catch (e) {
    if (axios.isCancel(e) || !read.current() || mine !== skuSeq) return
    // 某一页失败后立即中止本轮其余并发请求，保留已按序取到的进度供重试续拉
    skuRequest.cancel()
    skuLoadFailed.value = true
    if (!(e instanceof ApiError)) throw e
  } finally {
    if (mine === skuSeq) skusLoading.value = false
  }
}

function loadMoreSkus() {
  if (skusLoading.value || !form.materialId) return
  void loadSkus(skuCursor != null)
}

function reloadSkus() {
  if (skusLoading.value || !form.materialId) return
  void loadSkus(false)
}

function onPickMaterial(rows: PickedRows) {
  const row = (rows as MaterialPickRow[])[0]
  if (!row || row.materialId === form.materialId) return
  form.materialId = row.materialId
  form.materialSkuId = null
  names.material = `${row.materialCode} ${row.materialName}`
  void loadSkus()
}

// ---------- 款式 ----------
const pickingStyle = ref(false)

function onPickStyle(rows: PickedRows) {
  const row = (rows as StylePickRow[])[0]
  if (!row) return
  form.styleId = row.id
  names.style = `${row.code} ${row.name}`
}

const filteredSkuOptions = computed(() => filterSkuOptions(skuOptions.value, skuKeyword.value))
const skuNoDataText = computed(() => {
  if (skuKeyword.value.trim()) {
    return skusLoading.value ? '已取的 SKU 中暂未匹配，仍在继续加载' : '无匹配的 SKU'
  }
  return skuLoadFailed.value ? 'SKU 没取到' : '这个物料没有启用的 SKU'
})
const skuStatus = computed(() => {
  const loaded = skus.value.length
  const total = skuTotal.value
  if (skusLoading.value) {
    if (total != null) {
      return { tone: 'dim', text: `正在取 SKU：已取 ${formatSkuCount(loaded)} / ${formatSkuCount(total)}`, action: null, restart: false }
    }
    return { tone: 'dim', text: loaded > 0 ? `正在取 SKU：已取 ${formatSkuCount(loaded)}` : '正在取 SKU…', action: null, restart: false }
  }
  if (skuLoadFailed.value) {
    return {
      tone: 'danger',
      text: loaded > 0 ? `SKU 没取全，下拉里先列了 ${formatSkuCount(loaded)} 个` : 'SKU 没取到',
      action: '重试',
      restart: false,
    }
  }
  if (skuHasMore.value) {
    return {
      tone: 'pending',
      text: total != null
        ? `这个物料有 ${formatSkuCount(total)} 个启用的 SKU，下拉里先列了 ${formatSkuCount(loaded)} 个`
        : `下拉里先列了 ${formatSkuCount(loaded)} 个启用的 SKU，可能还有更多`,
      action: '再取',
      restart: false,
    }
  }
  if (total != null && loaded < total) {
    return {
      tone: 'danger',
      text: `这个物料有 ${formatSkuCount(total)} 个启用的 SKU，只取到 ${formatSkuCount(loaded)} 个`,
      action: '重新取',
      restart: true,
    }
  }
  return null
})
function onFilterSku(keyword: string) {
  skuKeyword.value = keyword
}
function onSkuVisibleChange(open: boolean) {
  if (!open) skuKeyword.value = ''
}

// ---------- 现价、单位、税率 ----------
const current = ref<CurrentPrice | null>(null)
let currentSeq = 0
/** 税率是按哪家供应商带的：换了供应商才重新带，不盖掉手改的 */
let taxFor: string | null = null

const priceRequest = useLatestRequest()
async function loadCurrent() {
  const read = priceRequest.begin()
  const mine = ++currentSeq
  const supplierId = form.supplierId
  if (!visible.value || !supplierId) {
    current.value = null
    return
  }
  const material = isMaterial.value
  try {
    const result = await read.run(() => priceApi.current({
      type: form.type,
      supplierId,
      materialId: material ? form.materialId ?? undefined : undefined,
      materialSkuId: material ? form.materialSkuId ?? undefined : undefined,
      styleId: material ? undefined : form.styleId ?? undefined,
      processMode: material ? undefined : form.processMode ?? undefined,
      date: form.effectiveDate,
    }, { silent: true }))
    if (!read.current()) return
    if (mine !== currentSeq) return
    current.value = result
    if (taxFor !== form.supplierId) {
      // 打开时自动带出来的不算"改过"，关掉不用问
      const untouched = !guard.dirty.value
      taxFor = form.supplierId
      form.taxPct = result.supplierTaxPct
      if (untouched) guard.markSaved()
    }
  } catch {
    if (!read.current()) return
    if (mine === currentSeq) current.value = null
  }
}

watch(
  () => [form.type, form.supplierId, form.materialId, form.materialSkuId, form.styleId, form.processMode, form.effectiveDate],
  () => void loadCurrent(),
)

const unitLabel = computed(() => {
  if (!isMaterial.value) return units.labelOf('PIECE') || '件'
  const unit = current.value?.unit ?? adjusting.value?.unit ?? skus.value[0]?.purchaseUnit
  return unit ? units.labelOf(unit) : '采购单位'
})

/** 那一天的现价，和这次要录的是不是同一层级（同一层级才算调价） */
const now = computed(() => current.value?.current ?? null)
const sameLevel = computed(() => !!now.value && (!isMaterial.value || (now.value.materialSkuId ?? null) === (form.materialSkuId ?? null)))
const samePrice = computed(() => sameLevel.value && form.price != null && Number(now.value!.price) === Number(form.price))

/** 对话框里的那一行提示 */
const hint = computed(() => {
  if (!form.supplierId || (isMaterial.value ? !form.materialId : !form.styleId || !form.processMode)) return null
  const day = shortDay(form.effectiveDate)
  const c = now.value
  if (!c) return { tone: 'dim', text: `${day} 还没有这家的价：第一次报价，原因可以不写` }
  const was = `现价 ${formatPrice(c.price)}（${shortDay(c.effectiveDate)} 起${c.materialSkuId ? '，这个颜色单独定的' : ''}）`
  if (!sameLevel.value) return { tone: 'dim', text: `${was}是所有颜色同价的：给这个颜色单独定价，原因可以不写` }
  if (samePrice.value) return { tone: 'danger', text: `${day} 的${was}，和这次一样，不用再录` }
  return { tone: 'pending', text: form.price != null ? `${was}→ ${formatPrice(form.price)}：调价要写原因` : `${was}：调价要写原因` }
})

// ---------- 校验、保存 ----------
const required = (message: string, when: () => boolean): FormItemRule => ({
  validator: (_rule, value, callback) => (when() && (value == null || value === '') ? callback(new Error(message)) : callback()),
  trigger: 'change',
})
const rules = computed(() => ({
  supplierId: [required(isMaterial.value ? '请选供应商' : '请选工厂', () => true)],
  materialId: [required('请选物料', () => isMaterial.value)],
  styleId: [required('请选款式', () => !isMaterial.value)],
  processMode: [required('请选加工方式', () => !isMaterial.value)],
  price: [
    required('请填单价', () => true),
    { validator: (_r: unknown, v: number | null, cb: (e?: Error) => void) => (v != null && !(v > 0) ? cb(new Error('单价要大于 0')) : cb()), trigger: 'change' },
  ],
  taxPct: [required('这家没设默认税率，请填', () => true)],
  reason: [{
    validator: (_r: unknown, v: string, cb: (e?: Error) => void) => (sameLevel.value && !v.trim() ? cb(new Error('和现价不一样，要写调价原因')) : cb()),
    trigger: 'blur',
  }],
}))

const saving = ref(false)

async function save() {
  // 没过的项旁边已经标红了，这里不再往外抛
  if (!(await formRef.value?.validate().catch(() => false))) return
  if (samePrice.value) {
    ElMessage.warning('和现价一样，不用再录')
    return
  }
  const material = isMaterial.value
  saving.value = true
  try {
    await priceApi.record({
      type: form.type,
      supplierId: form.supplierId!,
      materialId: material ? form.materialId : null,
      materialSkuId: material ? form.materialSkuId : null,
      styleId: material ? null : form.styleId,
      processMode: material ? null : form.processMode,
      price: form.price!,
      taxPct: form.taxPct,
      taxIncluded: form.taxIncluded,
      freightIncluded: form.freightIncluded,
      effectiveDate: form.effectiveDate,
      reason: form.reason.trim() || null,
      remark: form.remark.trim() || null,
    })
    ElMessage.success(`记下了：${formatPrice(form.price)} 元 / ${unitLabel.value}，${shortDay(form.effectiveDate)} 起生效`)
    visible.value = false
    emit('saved')
  } finally {
    saving.value = false
  }
}

/** 换类型、换组合时，上一次的校验提示不对了 */
watch(() => form.type, () => formRef.value?.clearValidate())
watch(visible, (on) => {
  if (!on) {
    skuRequest.cancel()
    ++skuSeq
    skusLoading.value = false
    skuKeyword.value = ''
    priceRequest.cancel()
  }
})
</script>

<template>
  <el-dialog v-model="visible" :title="adjusting ? '调价' : '录价格'" width="min(600px, 96vw)" :before-close="guard.beforeClose" append-to-body>
    <el-form ref="formRef" class="form-grid" :model="form" :rules="rules" label-position="top">
      <el-form-item v-if="types.length > 1" label="类型" class="full">
        <el-radio-group v-model="form.type">
          <el-radio-button v-for="t in types" :key="t" :value="t">{{ PRICE_TYPE_LABEL[t] }}</el-radio-button>
        </el-radio-group>
      </el-form-item>

      <el-form-item :label="isMaterial ? '供应商' : '工厂'" prop="supplierId">
        <div v-if="supplierFixed" class="fixed">{{ names.supplier }}</div>
        <SupplierSelect v-else v-model="form.supplierId" />
      </el-form-item>

      <template v-if="isMaterial">
        <el-form-item label="物料" prop="materialId">
          <div v-if="materialFixed" class="fixed">{{ names.material }}</div>
          <el-button v-else class="pick" @click="picking = true">
            <span v-if="names.material">{{ names.material }}</span>
            <span v-else class="dim">从物料库选</span>
          </el-button>
        </el-form-item>
        <el-form-item label="颜色 / SKU">
          <div v-if="adjusting" class="fixed">{{ names.sku }}</div>
          <template v-else>
            <el-select-v2
              v-model="form.materialSkuId"
              :options="filteredSkuOptions"
              :item-height="31"
              :loading="skusLoading && skus.length === 0"
              filterable
              :filter-method="onFilterSku"
              clearable
              :disabled="!form.materialId"
              placeholder="不选 = 所有颜色同价"
              :no-data-text="skuNoDataText"
              :value-on-clear="null"
              @visible-change="onSkuVisibleChange"
            >
              <template #default="{ item }">
                {{ item.label }} <span class="code dim">{{ item.code }}</span>
              </template>
            </el-select-v2>
            <div v-if="skuStatus" :class="['sku-status', skuStatus.tone]">
              <span>{{ skuStatus.text }}</span>
              <el-button
                v-if="skuStatus.action"
                link
                type="primary"
                size="small"
                class="sku-action"
                @click="skuStatus.restart ? reloadSkus() : loadMoreSkus()"
              >{{ skuStatus.action }}</el-button>
            </div>
          </template>
        </el-form-item>
      </template>
      <template v-else>
        <el-form-item label="款式" prop="styleId">
          <div v-if="styleFixed" class="fixed">{{ names.style }}</div>
          <el-button v-else class="pick" @click="pickingStyle = true">
            <span v-if="names.style">{{ names.style }}</span>
            <span v-else class="dim">从款式库选</span>
          </el-button>
        </el-form-item>
        <el-form-item label="加工方式" prop="processMode">
          <DictSelect v-model="form.processMode" type="process_mode" :disabled="!!adjusting" />
        </el-form-item>
      </template>

      <el-form-item :label="`单价（元 / ${unitLabel}）`" prop="price">
        <el-input-number v-model="form.price" :min="0" :controls="false" :value-on-clear="null" placeholder="如 18.5" />
      </el-form-item>
      <el-form-item label="税率（%）" prop="taxPct">
        <el-input-number v-model="form.taxPct" :min="0" :max="100" :precision="2" :controls="false" :value-on-clear="null" />
      </el-form-item>
      <el-form-item label="生效日期">
        <el-date-picker v-model="form.effectiveDate" type="date" value-format="YYYY-MM-DD" :clearable="false" />
      </el-form-item>
      <el-form-item label="价格里含">
        <el-checkbox v-model="form.taxIncluded">含税</el-checkbox>
        <el-checkbox v-model="form.freightIncluded">含运费</el-checkbox>
      </el-form-item>

      <p v-if="hint" :class="['hint', 'full', hint.tone]">{{ hint.text }}</p>

      <el-form-item label="调价原因" prop="reason" class="full">
        <el-input v-model="form.reason" maxlength="255" :placeholder="sameLevel ? '必填，如：原料涨价' : '第一次报价可以不写'" />
      </el-form-item>
      <el-form-item label="备注" class="full">
        <el-input v-model="form.remark" maxlength="255" />
      </el-form-item>
    </el-form>

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">记下这条价格</el-button>
    </template>
  </el-dialog>

  <DataPick v-model="picking" kind="sku" single @pick="onPickMaterial" />
  <DataPick v-model="pickingStyle" kind="style" single :params="{ includeDraft: true }" @pick="onPickStyle" />
</template>

<style scoped>
.form-grid :deep(.el-input-number),
.form-grid :deep(.el-date-editor.el-input),
.form-grid :deep(.el-select) {
  width: 100%;
}

.form-grid :deep(.el-input-number .el-input__inner) {
  text-align: left;
}

/* 定住的项：和输入框一样高，看得出是这一项、但不能改 */
.fixed {
  display: flex;
  width: 100%;
  min-height: 32px;
  align-items: center;
  padding: 0 11px;
  border-radius: var(--lm-radius);
  background: var(--lm-subtle);
  color: var(--lm-ink);
}

.pick {
  width: 100%;
  justify-content: flex-start;
}

.sku-status {
  width: 100%;
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.4;
}

.sku-status.dim {
  color: var(--lm-muted);
}

.sku-status.pending {
  color: var(--lm-pending-text);
}

.sku-status.danger {
  color: var(--lm-danger-text);
}

.sku-action {
  height: auto;
  margin-left: 4px;
  padding: 0;
  font-size: 12px;
  vertical-align: baseline;
}

.hint {
  margin: -4px 0 12px;
  font-size: 13px;
}

.hint.dim {
  color: var(--lm-muted);
}

.hint.pending {
  color: var(--lm-pending-text);
}

.hint.danger {
  color: var(--lm-danger-text);
}
</style>
