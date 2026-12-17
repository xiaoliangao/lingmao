<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { assistantApi } from '@/api/assistant'
import { aiModelApi } from '@/api/ocr'
import { aiSwitchApi } from '@/api/system'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import TableEmpty from '@/components/TableEmpty.vue'
import { useLatestRequest } from '@/composables/useLatestRequest'
import { useTable } from '@/composables/useTable'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { useUserStore } from '@/stores/user'
import { OCR_TASK_STATUS, ocrStatusLabel, type AiModelConfig, type AiModelForm, type OcrTaskRow } from '@/types/ocr'
import type { AiSwitch } from '@/types/system'
import { formatDateTime } from '@/utils/format'
import { shortcut } from '@/utils/shortcut'

/**
 * 管理后台 › AI 功能（RFC 017 §3.7、RFC 022 §7）：只给超级管理员。用户 11-30："Ai功能和识别功能是一个开关（同一个key）"。
 * - 一个总开关，管所有让模型碰系统的功能（助手、对账单和 BOM 表识别…）。改了立刻生效（后端每次都读）；别人的入口看登录信息的
 *   features.ai，刷新页面后才变。
 * - 一个模型服务：地址、Key 一套，助手用的模型和识别用的模型分开填（识别要能看图）。Key 加密存，只显示后 4 位；
 *   保存不调模型，"试一下"才调。助手服务几秒内跟上，不用重启。
 * - 助手服务起没起来（容器没起时助手点开说"没有启动"）。
 * - 最近的识别（对账单、BOM 表一起列，RFC 023 §3）：几页、用量、人改了几格（看识别准不准）、失败原因
 */
const FEATURES = [
  { name: '助手', what: `页面右下角的助手图标和 ${shortcut('K')} 里问单据、库存、进度，替用户查系统、回答带单据链接；只能查不能改`, live: true },
  { name: '对账单识别', what: '对方的对账单是照片、PDF 时，认成表格，人对着原件核对后比对', live: true },
  { name: 'BOM 表识别', what: '资料包的物料清单只有纸质的、PDF 的时，认成表格，人对着原件核对后和 Excel 一样导入', live: true },
  { name: '识别预填', what: '拍码单、报价截图、工艺单，识别后填进新建表单，人核对了再保存', live: false },
  { name: '企查查自动排查', what: '定期查供应商的工商和风险，结果送回供应商档案', live: false },
  { name: '后台归因', what: '把超耗、生产异常按原因归类', live: false },
]

const user = useUserStore()
const data = ref<AiSwitch | null>(null)
const loading = ref(false)
const saving = ref(false)

const loadRequest = useLatestRequest()
async function load() {
  const read = loadRequest.begin()
  loading.value = true
  try {
    const fetched = await read.run(() => aiSwitchApi.get())
    if (!read.current()) return
    data.value = fetched
  } catch (error) {
    if (read.current()) throw error
  } finally {
    if (read.current()) loading.value = false
  }
}

// ---------- 模型服务 ----------
const model = ref<AiModelConfig | null>(null)
const form = reactive<AiModelForm>({ baseUrl: '', apiKey: '', assistantModel: '', visionModel: '' })
const guard = useUnsavedChanges(form)
const savingModel = ref(false)
const testing = ref(false)

function fill(c: AiModelConfig) {
  model.value = c
  Object.assign(form, { baseUrl: c.baseUrl ?? '', apiKey: '', assistantModel: c.assistantModel ?? '', visionModel: c.visionModel ?? '' })
  guard.markSaved()
}

const host = computed(() => {
  try {
    return model.value?.baseUrl ? new URL(model.value.baseUrl).host : ''
  } catch {
    return ''
  }
})

async function saveModel() {
  if (!form.baseUrl.trim()) {
    ElMessage.warning('填接口地址')
    return
  }
  if (!form.assistantModel.trim() && !form.visionModel.trim()) {
    ElMessage.warning('助手用的模型、识别用的模型至少填一个')
    return
  }
  savingModel.value = true
  try {
    fill(await aiModelApi.save(form))
    ElMessage.success('存好了：点「试一下」看通不通')
    void checkService(6000)
  } finally {
    savingModel.value = false
  }
}

async function testModel() {
  testing.value = true
  try {
    ElMessage.success({ message: await aiModelApi.test(), duration: 8000 })
  } finally {
    testing.value = false
  }
}

async function clearModel() {
  await ElMessageBox.confirm('清掉以后助手用不了，对账单、BOM 表也不能识别照片、PDF（只能传 Excel）。', '清掉模型服务', {
    confirmButtonText: '清掉', cancelButtonText: '取消', type: 'warning',
  })
  fill(await aiModelApi.clear())
  ElMessage.success('清掉了')
  void checkService(6000)
}

// ---------- 助手服务起没起来 ----------
/** checking：在查；up：起来了（model 是它现在用不用得上模型）；down：没起来、连不上 */
const service = ref<{ state: 'checking' | 'up' | 'down'; model?: 'configured' | 'none' }>({ state: 'checking' })
let serviceCtrl: AbortController | null = null
onBeforeUnmount(() => serviceCtrl?.abort())

/** 最多等 3 秒（代理连不上时可能一直挂着）；助手 5 秒取一次模型参数，所以存完隔 6 秒再查 */
async function checkService(delayMs = 0) {
  serviceCtrl?.abort()
  const ctrl = new AbortController()
  serviceCtrl = ctrl
  service.value = { state: 'checking' }
  if (delayMs) await new Promise((r) => setTimeout(r, delayMs))
  const timer = setTimeout(() => ctrl.abort(), 3000 + delayMs)
  try {
    const h = await assistantApi.health(ctrl.signal)
    if (serviceCtrl === ctrl) service.value = { state: 'up', model: h.model }
  } catch {
    // 超时也算没起来；被新的一次查顶掉的不管
    if (serviceCtrl === ctrl) service.value = { state: 'down' }
  } finally {
    clearTimeout(timer)
  }
}

const serviceText = computed(() => {
  const s = service.value
  if (s.state === 'checking') return { tone: 'off' as const, label: '在查', text: '' }
  if (s.state === 'down') {
    return { tone: 'danger' as const, label: '没启动', text: '助手服务没起来，助手点开会说"没有启动"：请部署方看部署手册 10.5' }
  }
  if (s.model === 'configured') return { tone: 'done' as const, label: '正常', text: '' }
  return { tone: 'pending' as const, label: '没配模型', text: '服务起来了，下面填好助手用的模型就能问（存完几秒后生效）' }
})

onMounted(() => {
  void load()
  void aiModelApi.config().then(fill)
  void checkService()
})

/** 开关不直接改值：先说清楚打开后谁能用什么、数据发到哪，后端改成功了再按返回的显示 */
async function toggle(): Promise<boolean> {
  if (!data.value || saving.value) return false
  const on = !data.value.enabled
  let message = '关闭后，谁也问不了助手（正在答的那一句再查系统会被拒），对账单、BOM 表也不能识别照片、PDF；对话记录、识别记录照常留着，再打开接着用。'
  if (on) {
    const c = model.value
    message = `打开后，角色里勾了"使用智能助手"的人能点页面右下角的助手图标、或在 ${shortcut('K')} 里问助手（只能查、不能改）；`
      + '对账单、BOM 表能识别照片、PDF。'
    if (!c?.assistantReady && !c?.visionReady) {
      message += '下面的模型服务还没填好，填好之前助手是灰的、对账单和 BOM 表不能识别。'
    } else if (c.mode === 'self-hosted') {
      message += `问题、查到的数据和对账单、BOM 表的照片发给公司内网部署的模型（${host.value}），不出公司。`
    } else {
      message += `问题、助手查到的数据和对账单、BOM 表的照片会发给外部的模型服务（${host.value}），数据离开公司。`
    }
  }
  try {
    await ElMessageBox.confirm(message, on ? '打开 AI 功能' : '关闭 AI 功能',
      { confirmButtonText: on ? '打开' : '关闭', cancelButtonText: '取消', type: on ? 'info' : 'warning' })
  } catch {
    return false
  }
  saving.value = true
  try {
    data.value = await aiSwitchApi.set(on)
    if (user.info) user.info.features = { ...user.info.features, ai: data.value.enabled }
    ElMessage.success(on ? 'AI 功能已打开' : 'AI 功能已关闭')
  } finally {
    saving.value = false
  }
  return false
}

const { page, size, pageSizes, list, total, loading: tasksLoading, error: tasksError, load: loadTasks, search } = useTable({ fetch: aiModelApi.ocrTasks, query: {} })
const seconds = (ms: number | null) => (ms == null ? '' : `${(ms / 1000).toFixed(1)} 秒`)
const tokens = (r: OcrTaskRow) => (r.inputTokens == null ? '' : `${r.inputTokens} + ${r.outputTokens ?? 0}`)
</script>

<template>
  <div>
    <PageHeader title="AI 功能" sub="一个开关、一个模型服务，管助手和照片、PDF 识别；改了立刻生效" />

    <div class="page">
      <section v-loading="loading" class="panel switch-row">
        <div>
          <div class="switch-title">AI 功能</div>
          <div v-if="data?.updatedAt" class="dim">
            上次 {{ data.updatedBy ?? '（账号查不到）' }} 在 {{ formatDateTime(data.updatedAt) }} {{ data.enabled ? '打开' : '关闭' }}
          </div>
          <div v-else-if="data" class="dim">装好以后还没人改过</div>
        </div>
        <el-switch
          :model-value="data?.enabled ?? false"
          :disabled="!data"
          :loading="saving"
          :before-change="toggle"
          active-text="开"
          inactive-text="关"
          inline-prompt
          size="large"
        />
      </section>

      <section v-loading="!model" class="panel">
        <div class="panel-head">模型服务</div>
        <div v-if="model" class="panel-body">
          <div class="status-line">
            <span>助手</span>
            <StatusTag :tone="model.assistantReady ? 'done' : 'off'">{{ model.assistantReady ? model.assistantModel : '没填' }}</StatusTag>
            <span>照片、PDF 识别</span>
            <StatusTag :tone="model.visionReady ? 'done' : 'off'">{{ model.visionReady ? model.visionModel : '没填' }}</StatusTag>
            <span>助手服务</span>
            <StatusTag :tone="serviceText.tone">{{ serviceText.label }}</StatusTag>
            <span v-if="serviceText.text" class="dim small">{{ serviceText.text }}</span>
          </div>
          <p v-if="model.updateTime" class="dim small gap">{{ model.updateByName ?? '' }} {{ formatDateTime(model.updateTime) }} 保存</p>
          <el-alert v-if="model.secretUnreadable" type="warning" :closable="false" show-icon class="gap"
            title="存的 Key 解不开了（换了服务器或 JWT_SECRET），重填一下再保存" />
          <el-form label-position="top" class="form-grid gap" @submit.prevent>
            <el-form-item label="接口地址（OpenAI 兼容，写到 /v1）" required>
              <el-input v-model="form.baseUrl" maxlength="255" placeholder="如阿里云百炼：https://dashscope.aliyuncs.com/compatible-mode/v1" />
            </el-form-item>
            <el-form-item label="Key（助手和识别共用）">
              <el-input v-model="form.apiKey" type="password" show-password autocomplete="new-password" maxlength="256"
                :placeholder="model?.keyHint && !model.secretUnreadable ? `已存 ${model.keyHint}，不改就空着` : '模型服务给的 API Key'" />
            </el-form-item>
            <el-form-item label="助手用的模型">
              <el-input v-model="form.assistantModel" maxlength="64" placeholder="要能调工具，如 qwen-plus；空着助手用不了" />
            </el-form-item>
            <el-form-item label="识别用的模型（要能看图）">
              <el-input v-model="form.visionModel" maxlength="64" placeholder="如 qwen-vl-max、qwen3-vl-plus；空着不能识别" />
            </el-form-item>
          </el-form>
          <div class="actions">
            <el-button type="primary" :loading="savingModel" @click="saveModel">保存</el-button>
            <el-button :disabled="!model?.assistantReady && !model?.visionReady" :loading="testing" @click="testModel">试一下</el-button>
            <el-button v-if="model?.baseUrl" @click="clearModel">清掉</el-button>
            <el-button link :loading="service.state === 'checking'" @click="checkService()">再查一下助手服务</el-button>
            <span class="dim small">按量计费的服务每问一句、每识别一页都要花钱</span>
          </div>
        </div>
      </section>

      <el-table :data="FEATURES" empty-text="" class="features">
        <el-table-column prop="name" label="管哪几样" width="140" />
        <el-table-column prop="what" label="做什么" min-width="320" />
        <el-table-column label="状态" width="120">
          <template #default="{ row }">
            <StatusTag :tone="row.live ? 'active' : 'off'">{{ row.live ? '已上线' : '还没上线' }}</StatusTag>
          </template>
        </el-table-column>
      </el-table>

      <div class="list-head">
        <h3>最近的识别</h3>
        <el-button icon="Refresh" :loading="tasksLoading" @click="search">刷新</el-button>
      </div>
      <el-table v-loading="tasksLoading" :data="list" scrollbar-always-on>
        <el-table-column label="时间" width="150">
          <template #default="{ row }">{{ formatDateTime(row.createTime) }}</template>
        </el-table-column>
        <el-table-column label="识别的" width="80">
          <template #default="{ row }">{{ (row as OcrTaskRow).kind === 'BOM' ? 'BOM 表' : '对账单' }}</template>
        </el-table-column>
        <el-table-column label="单据" width="150" class-name="code">
          <template #default="{ row }">
            <router-link v-if="(row as OcrTaskRow).kind === 'BOM'" class="link"
              :to="{ path: `/styles/${row.styleId}`, query: { tab: 'techpack', techPackId: row.techPackId } }">{{ row.styleCode }}</router-link>
            <router-link v-else class="link" :to="`/statements/${row.statementId}`">{{ row.statementNo }}</router-link>
          </template>
        </el-table-column>
        <el-table-column label="供应商" width="120">
          <template #default="{ row }">{{ row.partnerName ?? '—' }}</template>
        </el-table-column>
        <el-table-column prop="createByName" label="谁识别的" width="90" />
        <el-table-column prop="pages" label="页数" width="70" class-name="num" align="right" />
        <el-table-column label="用量（token）" width="130" class-name="num" align="right">
          <template #default="{ row }">{{ tokens(row as OcrTaskRow) }}</template>
        </el-table-column>
        <el-table-column label="用时" width="90" class-name="num" align="right">
          <template #default="{ row }">{{ seconds(row.durationMs) }}</template>
        </el-table-column>
        <el-table-column label="人改了几格" width="100" class-name="num" align="right">
          <template #default="{ row }">{{ row.editedCells ?? '' }}</template>
        </el-table-column>
        <el-table-column label="失败原因" min-width="160">
          <template #default="{ row }">{{ row.error ?? '' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="120" fixed="right">
          <template #default="{ row }">
            <StatusTag :tone="OCR_TASK_STATUS[(row as OcrTaskRow).status]?.tone ?? 'off'">{{ ocrStatusLabel(row as OcrTaskRow) }}</StatusTag>
          </template>
        </el-table-column>
        <template #empty><TableEmpty :error="tasksError" text="还没识别过：对账单详情里点「识别照片、PDF」、物料清单导入里点「传照片、PDF」才有" @retry="loadTasks" /></template>
      </el-table>
      <el-pagination v-if="!tasksError" v-model:current-page="page" v-model:page-size="size" :page-sizes="pageSizes" :total="total"
        class="pagination" layout="total, sizes, prev, pager, next" />
    </div>
  </div>
</template>

<style scoped>
.switch-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 14px 16px;
  margin-bottom: 16px;
}
.switch-title {
  font-weight: 600;
  margin-bottom: 4px;
}
.panel {
  margin-bottom: 16px;
}
.status-line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.status-line > span:not(.small):not(:first-child) {
  margin-left: 12px;
}
.gap {
  margin-top: 12px;
}
.small {
  font-size: 12px;
}
.actions {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}
.features {
  margin-bottom: 16px;
}
.list-head {
  display: flex;
  gap: 12px;
  align-items: center;
  margin: 8px 0 10px;
}
.list-head h3 {
  flex: 1;
  margin: 0;
  font-size: 15px;
}
</style>
