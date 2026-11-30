<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { notifyApi } from '@/api/notify'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import { useLatestRequest } from '@/composables/useLatestRequest'
import { useTable } from '@/composables/useTable'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import {
  NOTIFY_ERROR, NOTIFY_MESSAGE_STATUS, type DingTalkConfig, type DingTalkConfigForm, type NotifyEvent, type NotifyMessageRow, type NotifySettings,
} from '@/types/notify'
import { formatDateTime } from '@/utils/format'

/**
 * 管理后台 › 消息推送（RFC 019 §4、RFC 022 §3，甲方 11-27 答 Q65）：只给超级管理员。
 * 钉钉应用的 Client ID、Client Secret 在这里填（保存前后端去钉钉验一下；Secret 加密存、只显示后 4 位），
 * 没填的用部署配置里的；AgentId 填了发工作通知，空着用应用的机器人单聊。推哪几种在这里勾，立刻生效。
 * 下面是最近发的消息：没发出去的写原因、能重发
 */
const settings = ref<NotifySettings | null>(null)
const saving = ref(false)
const testing = ref(false)

const settingsRequest = useLatestRequest()
/** 没取到（网络断了、500）：不一直转圈，给一个重试 */
const settingsFailed = ref(false)
async function loadSettings() {
  const read = settingsRequest.begin()
  try {
    const s = await read.run(() => notifyApi.settings())
    if (read.current()) {
      settings.value = s
      settingsFailed.value = false
    }
  } catch {
    if (read.current()) settingsFailed.value = true
  }
}
onMounted(() => void loadSettings())

// ---------- 钉钉应用的参数 ----------
const ding = ref<DingTalkConfig | null>(null)
const dingForm = reactive<DingTalkConfigForm>({ clientId: '', clientSecret: '', agentId: '', robotCode: '' })
const dingGuard = useUnsavedChanges(dingForm)
const savingDing = ref(false)

function fillDing(c: DingTalkConfig) {
  ding.value = c
  // 部署配置里的不填进表单：表单只管管理后台这一套
  const mine = c.source === 'ADMIN'
  Object.assign(dingForm, {
    clientId: mine ? (c.clientId ?? '') : '',
    clientSecret: '',
    agentId: mine ? (c.agentId ?? '') : '',
    robotCode: mine && c.robotCode !== c.clientId ? (c.robotCode ?? '') : '',
  })
  dingGuard.markSaved()
}
onMounted(async () => fillDing(await notifyApi.dingTalk()))

const dingSource = () => {
  const c = ding.value
  if (!c || c.source === 'NONE') return '没配置：填钉钉应用的 Client ID、Client Secret'
  const how = c.mode === 'WORK_NOTICE' ? `发工作通知（AgentId ${c.agentId}）` : `用应用的机器人单聊发（robotCode ${c.robotCode}）`
  if (c.source === 'ENV') return `用的是部署配置（.env）里的应用 ${c.clientId}，${how}；在下面填了以后用这里的`
  return `${how}；${c.updateByName ?? ''} ${formatDateTime(c.updateTime)} 保存`
}

async function saveDing() {
  if (!dingForm.clientId.trim()) {
    ElMessage.warning('填 Client ID')
    return
  }
  savingDing.value = true
  try {
    fillDing(await notifyApi.saveDingTalk(dingForm))
    ElMessage.success('钉钉认了这对 Client ID、Secret，存好了，立刻生效：点「给我发一条测试消息」试试')
    void loadSettings()
  } finally {
    savingDing.value = false
  }
}

async function clearDing() {
  const env = ding.value?.envConfigured
  await ElMessageBox.confirm(env ? '清掉以后用部署配置（.env）里的那个应用发。' : '清掉以后钉钉消息都不发了，直到重新填上。',
    '清掉管理后台填的钉钉参数', { confirmButtonText: '清掉', cancelButtonText: '取消', type: 'warning' })
  fillDing(await notifyApi.clearDingTalk())
  ElMessage.success('清掉了')
  void loadSettings()
}

async function toggle(event: NotifyEvent, on: boolean) {
  if (!settings.value) return
  const events = settings.value.events.filter((e) => (e.value === event ? on : e.enabled)).map((e) => e.value)
  saving.value = true
  try {
    settings.value = await notifyApi.setEvents(events)
    ElMessage.success(on ? '已打开' : '已关闭，这种消息不再发')
  } finally {
    saving.value = false
  }
}

async function test() {
  testing.value = true
  try {
    ElMessage.success(await notifyApi.test())
    void search()
  } finally {
    testing.value = false
  }
}

const failedOnly = ref(false)
const { query, page, size, pageSizes, list, total, loading, search } = useTable({
  fetch: notifyApi.messages,
  query: { failed: undefined as boolean | undefined },
})
function switchFailed(v: boolean) {
  query.failed = v ? true : undefined
  void search()
}

const retrying = ref<string | null>(null)
async function retry(row: NotifyMessageRow) {
  if (retrying.value) return
  retrying.value = row.id
  try {
    await notifyApi.retry(row.id)
    ElMessage.success('已放回发件箱，几秒内重发：过一会儿点"刷新"看发出去没有')
    await Promise.all([search(), loadSettings()])
  } finally {
    retrying.value = null
  }
}
function refresh() {
  void search()
  void loadSettings()
}

function errorText(row: NotifyMessageRow) {
  if (!row.errorCode || row.status === 'SUCCEEDED') return ''
  return NOTIFY_ERROR[row.errorCode] ?? row.errorCode
}
</script>

<template>
  <div>
    <PageHeader title="消息推送" sub="单据被驳回、货期预警发到钉钉" />

    <div class="page">
      <section v-loading="!settings && !settingsFailed" class="panel">
        <div class="panel-head">钉钉</div>
        <div v-if="!settings && settingsFailed" class="panel-body status">
          <span class="dim">没取到钉钉的设置</span>
          <el-button @click="loadSettings">重试</el-button>
        </div>
        <div v-if="settings" class="panel-body">
          <div class="status">
            <div class="row">
              <StatusTag :tone="settings.configured ? 'done' : 'off'">{{ settings.configured ? '已配置' : '没配置' }}</StatusTag>
              <span class="dim">{{ dingSource() }}</span>
            </div>
            <el-button :disabled="!settings.configured" :loading="testing" @click="test">给我发一条测试消息</el-button>
          </div>
          <el-alert v-if="ding?.secretUnreadable" type="warning" :closable="false" show-icon class="gap"
            title="存的 Client Secret 解不开了（换了服务器或 JWT_SECRET），重填一下再保存" />
          <p v-if="settings.configured && !settings.linkConfigured" class="dim small gap">没配系统地址（SCM_PUBLIC_URL），消息不带"打开"按钮</p>
          <el-form label-position="top" class="form-grid gap" @submit.prevent>
            <el-form-item label="Client ID（AppKey）" required>
              <el-input v-model="dingForm.clientId" placeholder="钉钉开发者后台 › 应用 › 凭证与基础信息" maxlength="64" />
            </el-form-item>
            <el-form-item label="Client Secret（AppSecret）">
              <el-input v-model="dingForm.clientSecret" type="password" show-password autocomplete="new-password" maxlength="128"
                :placeholder="ding?.source === 'ADMIN' && ding.secretHint && !ding.secretUnreadable ? `已存 ${ding.secretHint}，不改就空着` : '和 Client ID 在同一页'" />
            </el-form-item>
            <el-form-item label="AgentId（选填）">
              <el-input v-model="dingForm.agentId" placeholder="空着用应用的机器人单聊发；填了发工作通知" maxlength="19" />
            </el-form-item>
            <el-form-item label="robotCode（选填）">
              <el-input v-model="dingForm.robotCode" placeholder="空着就是 Client ID" maxlength="64" />
            </el-form-item>
          </el-form>
          <div class="actions">
            <el-button type="primary" :loading="savingDing" @click="saveDing">保存</el-button>
            <el-button v-if="ding?.source === 'ADMIN'" @click="clearDing">{{ ding.envConfigured ? '清掉，用部署配置里的' : '清掉' }}</el-button>
            <span class="dim small">钉钉按用户档案上的手机号找人：应用要开「根据手机号获取成员基本信息」权限</span>
          </div>
        </div>
      </section>

      <section v-if="settings" class="panel">
        <div class="panel-head">推哪几种</div>
        <div class="panel-body events">
          <label v-for="e in settings.events" :key="e.value" class="event">
            <el-checkbox :model-value="e.enabled" :disabled="saving" @change="(v) => toggle(e.value, v === true)" />
            <span>
              <b>{{ e.label }}</b>
              <span class="dim">{{ e.description }}</span>
            </span>
          </label>
        </div>
      </section>

      <div class="list-head">
        <h3>最近的消息</h3>
        <el-segmented
          v-model="failedOnly"
          :options="[{ label: '全部', value: false }, { label: `没发出去的 ${settings?.failedCount ?? ''}`, value: true }]"
          @change="switchFailed"
        />
        <el-button class="refresh" icon="Refresh" :loading="loading" @click="refresh">刷新</el-button>
      </div>
      <el-table v-loading="loading" :data="list" scrollbar-always-on
        :empty-text="failedOnly ? '没有发失败的消息' : '还没发过消息：钉钉配好、有单据被驳回或者每天早上有预警时才发'">
        <el-table-column label="时间" width="150">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column prop="eventLabel" label="种类" width="110" />
        <el-table-column label="发给" width="110">
          <template #default="{ row }">{{ row.recipientName ?? '（账号查不到）' }}</template>
        </el-table-column>
        <el-table-column prop="title" label="标题" min-width="180" />
        <el-table-column label="原因" min-width="220">
          <template #default="{ row }">{{ errorText(row as NotifyMessageRow) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="130" fixed="right">
          <template #default="{ row }">
            <StatusTag :tone="NOTIFY_MESSAGE_STATUS[row.status as keyof typeof NOTIFY_MESSAGE_STATUS]?.tone ?? 'off'">
              {{ NOTIFY_MESSAGE_STATUS[row.status as keyof typeof NOTIFY_MESSAGE_STATUS]?.label ?? row.status }}
            </StatusTag>
            <el-button v-if="row.status === 'DEAD_LETTER' || row.status === 'CANCELLED'" link type="primary"
              :loading="retrying === row.id" :disabled="retrying !== null && retrying !== row.id" @click="retry(row as NotifyMessageRow)">重发</el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination v-model:current-page="page" v-model:page-size="size" :page-sizes="pageSizes" :total="total"
        class="pagination" layout="total, sizes, prev, pager, next" />
    </div>
  </div>
</template>

<style scoped>
.panel {
  margin-bottom: 16px;
}
.status {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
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
.status .row {
  display: flex;
  align-items: center;
  gap: 10px;
}
.events {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.event {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  cursor: pointer;
}
.event b {
  display: block;
  font-weight: 600;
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
