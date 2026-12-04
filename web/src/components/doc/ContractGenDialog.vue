<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { contractApi, contractTemplateApi } from '@/api/contract'
import { CONTRACT_SOURCE, type ContractPreview, type ContractSource, type TemplateRow } from '@/types/contract'
import { bindCompanyApi } from '@/utils/companyScope'
import { formatMoney } from '@/utils/format'

/**
 * 从采购单 / 生产单生成合同（RFC 020 §4，PRD §6.11.2）：选模板 → 预览（每个占位符填什么、明细表、待手填项）→ 确认。
 * 不能生成的（单据没审核、供应商不是合作中、没填信用代码、已有有效合同）在上面红条列出来，确认按钮灰掉。
 *
 *   <ContractGenDialog v-model="genVisible" source-type="PURCHASE_ORDER" :source-id="id" :doc-no="detail.no" :company-id="detail.companyId" @created="reload" />
 *
 * companyId 是单据的主体：预览、生成都是写接口，后端要核对 X-Company-Id 和单据一致，不带就 400"缺少单据主体"
 */
const props = defineProps<{ sourceType: ContractSource; sourceId: string; docNo: string; companyId: string }>()
const api = bindCompanyApi(contractApi, () => props.companyId)
const emit = defineEmits<{ created: [] }>()
const visible = defineModel<boolean>({ default: false })
const router = useRouter()
/** 模板里写 {{ 会被当成插值，放在这里 */
const DETAIL_PH = '{' + '{明细}' + '}'

const kind = computed(() => CONTRACT_SOURCE[props.sourceType].kind)
const templates = ref<TemplateRow[]>([])
const templateId = ref<string | null>(null)
const preview = ref<ContractPreview | null>(null)
const loading = ref(false)
const creating = ref(false)

watch(visible, async (open) => {
  if (!open) return
  preview.value = null
  templates.value = await contractTemplateApi.list({ kind: kind.value, enabledOnly: true })
  templateId.value = templates.value[0]?.id ?? null
  if (templateId.value) void loadPreview()
})

async function loadPreview() {
  if (!templateId.value) return
  loading.value = true
  try {
    preview.value = await api.preview({ sourceType: props.sourceType, sourceId: props.sourceId, templateId: templateId.value })
  } finally {
    loading.value = false
  }
}

const valueRows = computed(() => Object.entries(preview.value?.values ?? {}).map(([name, value]) => ({ name, value })))

async function create() {
  if (!templateId.value) return
  creating.value = true
  try {
    const c = await api.create({ sourceType: props.sourceType, sourceId: props.sourceId, templateId: templateId.value })
    visible.value = false
    emit('created')
    ElMessage.success(`生成了合同 ${c.no}，下载 Excel 去签`)
    await router.push(`/contracts/${c.id}`)
  } finally {
    creating.value = false
  }
}
</script>

<template>
  <el-dialog v-model="visible" :title="`生成${CONTRACT_SOURCE[sourceType].label}：${docNo}`" width="min(820px, 96vw)">
    <el-alert v-if="!templates.length" type="info" :closable="false" show-icon
      :title="`还没有在用的${CONTRACT_SOURCE[sourceType].label}模板，先到 资料 › 合同 › 模板 导入`" />
    <template v-else>
      <div class="pick">
        <span class="dim">模板</span>
        <el-select v-model="templateId" filterable style="width: 280px" @change="loadPreview">
          <el-option v-for="t in templates" :key="t.id" :label="`${t.name} V${t.versionNo}`" :value="t.id" />
        </el-select>
        <span v-if="preview" class="grow" />
        <span v-if="preview" class="dim">金额 <b class="num">{{ formatMoney(preview.amount) }}</b></span>
      </div>

      <div v-loading="loading">
        <template v-if="preview">
          <el-alert v-if="preview.problems.length" type="error" :closable="false" show-icon class="banner" title="现在不能生成">
            <div v-for="p in preview.problems" :key="p">{{ p }}</div>
          </el-alert>
          <el-alert v-if="preview.missing.length" type="warning" :closable="false" show-icon class="banner"
            :title="`待手填：${preview.missing.join('、')}（系统里没有，打印出来手写）`" />

          <el-table :data="valueRows" row-key="name" max-height="300" :show-overflow-tooltip="false">
            <el-table-column label="占位符" width="140">
              <template #default="{ row }"><span class="code">{{ row.name }}</span></template>
            </el-table-column>
            <el-table-column label="填的值">
              <template #default="{ row }"><span class="pre">{{ row.value || '—' }}</span></template>
            </el-table-column>
          </el-table>

          <template v-if="preview.detail">
            <div class="sub-head">明细（生成时从 {{ DETAIL_PH }} 那一格往下展开）</div>
            <el-table :data="[...preview.detail.rows, preview.detail.total]" max-height="260" scrollbar-always-on>
              <el-table-column v-for="(h, i) in preview.detail.headers" :key="i" :label="h" :min-width="preview.detail.formats[i] ? 80 : 110"
                :class-name="preview.detail.formats[i] ? 'num' : ''" :align="preview.detail.formats[i] ? 'right' : 'left'">
                <template #default="{ row }">{{ (row as string[])[i] }}</template>
              </el-table-column>
            </el-table>
          </template>
        </template>
      </div>
    </template>

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="creating" :disabled="!preview || preview.problems.length > 0" @click="create">确认生成合同</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.pick {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 12px;
}

.grow {
  flex: 1;
}

.banner {
  margin-bottom: 10px;
}

.sub-head {
  margin: 14px 0 6px;
  font-weight: 600;
}

.pre {
  white-space: pre-wrap;
}
</style>
