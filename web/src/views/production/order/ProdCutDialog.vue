<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { productionApi as productionApiBase } from '@/api/production'
import SkuMatrix from '@/components/SkuMatrix.vue'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import type { ProductionDetail } from '@/types/production'
import { formatQty } from '@/utils/format'
import { bindCompanyApi } from '@/utils/companyScope'
import { hasCutQty, useCutMatrix } from './cutMatrix'

/**
 * 登记裁床数（docs/api/05 §3.6.3，RFC 013 §4，甲方 11-18 答 Q09）：
 *
 *   <ProdCutDialog v-model="visible" :doc="detail" @updated="refresh" />
 *
 * - 每格填这个 SKU 实际裁了多少件；空着 = 没登记，回货照旧按件数算。登记了的，回货上限 ⌊裁床数 × 1.05⌋、回够 97% 算完成
 * - 每格上限 ⌊件数 × 1.05⌋（超了标红）；比已回的还少（minCutQty）也标红，不拦输入，以后端为准
 * - 只发改了的格子
 * - 和报"裁剪"节点填的是同一份数（RFC 023 §21）：这里改了，裁剪节点的件数后端跟着重算
 */
const visible = defineModel<boolean>({ required: true })

const props = defineProps<{
  doc: ProductionDetail
}>()

const emit = defineEmits<{
  updated: []
}>()

const productionApi = bindCompanyApi(productionApiBase, () => props.doc.companyId)
const submitting = ref(false)
const form = reactive({ qtys: {} as Record<string, number> })
const guard = useUnsavedChanges(form, visible)

const cut = useCutMatrix(() => props.doc.items)
const total = computed(() => cut.total(form.qtys))

async function fillByOrderQty() {
  if (hasCutQty(form.qtys)) {
    const ok = await ElMessageBox.confirm('格子里已有裁床数，确定按加工数覆盖？', '按加工数填', {
      confirmButtonText: '覆盖填入',
      cancelButtonText: '取消',
    }).then(() => true, () => false)
    if (!ok) return
  }
  form.qtys = cut.byOrderQty()
}

async function clearCutQtys() {
  if (!hasCutQty(form.qtys)) return
  const ok = await ElMessageBox.confirm('确定清空当前已填的全部裁床数？', '清空裁床数', {
    confirmButtonText: '清空',
    cancelButtonText: '取消',
  }).then(() => true, () => false)
  if (!ok) return
  form.qtys = {}
}

watch(visible, (on) => {
  if (!on) return
  form.qtys = cut.initial()
  guard.markSaved()
})

async function submit() {
  const items = cut.changed(form.qtys)
  if (!items.length) {
    ElMessage.info('裁床数没有改')
    return
  }
  submitting.value = true
  try {
    await productionApi.registerCut(props.doc.id, { items })
    guard.markSaved()
    visible.value = false
    ElMessage.success(`登记了 ${items.length} 个 SKU 的裁床数`)
    emit('updated')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog v-model="visible" :title="`登记裁床数 · ${doc.no}`" width="760px" :close-on-click-modal="false" :before-close="guard.beforeClose">
    <div class="sec-title num">
      <div class="sec-left">
        <strong>裁床数</strong>
        <span class="dim">合计 {{ formatQty(total) }} 件 · 登记了的按裁床数算回货上限（多 5%）和回齐</span>
      </div>
      <div class="sec-acts">
        <button type="button" class="hdr-btn" @click="clearCutQtys">清空</button>
        <button type="button" class="hdr-btn primary" @click="fillByOrderQty">按加工数填</button>
      </div>
    </div>
    <SkuMatrix v-model="form.qtys" :sizes="doc.sizes" :colors="cut.colors.value" :skus="cut.cells.value" :max="cut.maxOf" :error="cut.tooFew" :sub="cut.sub" />
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="submit">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.sec-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 6px;
  font-size: 12.5px;
}

.sec-left,
.sec-acts {
  display: flex;
  align-items: center;
  gap: 10px;
}

</style>
