<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { notifyApi } from '@/api/notify'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import TableEmpty from '@/components/TableEmpty.vue'
import { useLatestRequest } from '@/composables/useLatestRequest'
import { useTable } from '@/composables/useTable'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import {
  DINGTALK_BIND_LABEL, DINGTALK_USER_STATE, NOTIFY_ERROR, NOTIFY_MESSAGE_STATUS, ROBOT_STATE, type DingTalkConfig, type DingTalkConfigForm,
  type DingTalkMember, type DingTalkUserRow, type DingTalkUsers, type NotifyEvent, type NotifyMessageRow, type NotifySettings, type RobotSettings,
  type RobotSettingsForm,
} from '@/types/notify'
import { formatDateTime } from '@/utils/format'

/**
 * 管理后台 › 消息推送（RFC 019 §4、RFC 022 §3，甲方 11-27 答 Q65）：只给超级管理员。
 * 钉钉应用的 Client ID、Client Secret 在这里填（保存前后端去钉钉验一下；Secret 加密存、只显示后 4 位），
 * 没填的用部署配置里的；AgentId 填了发工作通知，空着用应用的机器人单聊。推哪几种在这里勾，立刻生效。
 * "机器人"（RFC 035 §3.6）：开了以后用 Stream 模式收私聊，绑定过的人能在钉钉里问数、审单；这里看连上没有。
 * "钉钉里是谁"：系统账号按名字对应钉钉里的人（RFC 022 §3.1，不按手机号），对不上、重名的手动选；本人在钉钉里确认过的标"本人确认"。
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

// ---------- 机器人（RFC 035 §3.6） ----------
const robot = ref<RobotSettings | null>(null)
const robotForm = reactive<RobotSettingsForm>({ enabled: false, cardTemplateId: '' })
const robotGuard = useUnsavedChanges(robotForm)
const savingRobot = ref(false)

function fillRobot(r: RobotSettings) {
  robot.value = r
  Object.assign(robotForm, { enabled: r.enabled, cardTemplateId: r.cardTemplateId })
  robotGuard.markSaved()
}
async function loadRobot() {
  const r = await notifyApi.robot()
  // 只刷新状态：表单改了没存的不盖掉
  if (robotGuard.dirty.value) robot.value = r
  else fillRobot(r)
}
onMounted(() => void loadRobot())

async function saveRobot() {
  savingRobot.value = true
  try {
    fillRobot(await notifyApi.saveRobot(robotForm))
    ElMessage.success(robotForm.enabled ? '保存了，几秒内连上钉钉' : '保存了，机器人不再收消息')
    recheckRobot()
  } finally {
    savingRobot.value = false
  }
}

/** 连钉钉要几秒：过一会儿自己再看一次（钉钉参数改了也是） */
let robotTimer: ReturnType<typeof setTimeout> | null = null
function recheckRobot() {
  void loadRobot()
  if (robotTimer) clearTimeout(robotTimer)
  robotTimer = setTimeout(() => {
    robotTimer = null
    void loadRobot()
  }, 4000)
}
onBeforeUnmount(() => {
  if (robotTimer) clearTimeout(robotTimer)
})

function robotText() {
  const r = robot.value
  if (!r) return ''
  if (r.state === 'ERROR') return r.error ?? ''
  if (r.state === 'OFF') return r.enabled ? '开着，但钉钉还没配好' : '关着：钉钉里发消息给机器人没有回应'
  if (r.state === 'CONNECTING') return '在连钉钉…'
  const last = r.lastMessageAt ? ` · 最近一条消息 ${formatDateTime(r.lastMessageAt)}` : ''
  return `本人确认绑定了 ${r.confirmedCount} 个人${last}`
}

// ---------- 钉钉里是谁（按名字对应，RFC 022 §3.1） ----------
const bindings = ref<DingTalkUsers | null>(null)
const bindingsLoading = ref(false)
const matching = ref(false)
const todoOnly = ref(true)
const todoCount = computed(() => bindings.value?.rows.filter((r) => r.state !== 'BOUND').length ?? 0)
const bindingRows = computed(() => (bindings.value?.rows ?? []).filter((r) => !todoOnly.value || r.state !== 'BOUND'))

async function loadBindings() {
  bindingsLoading.value = true
  try {
    bindings.value = await notifyApi.dingTalkUsers()
  } finally {
    bindingsLoading.value = false
  }
}
onMounted(() => void loadBindings())

function stateText(r: DingTalkUserRow) {
  if (r.state === 'MANY') return `钉钉里有 ${r.candidates} 个同名`
  return DINGTALK_USER_STATE[r.state].label
}

async function matchByName() {
  matching.value = true
  try {
    const v = await notifyApi.matchDingTalkUsers()
    bindings.value = v
    const left = v.rows.filter((r) => r.state !== 'BOUND').length
    ElMessage.success(`新对上 ${v.newlyBound ?? 0} 个${left ? `，还有 ${left} 个要手动选` : '，全部对上了'}`)
  } finally {
    matching.value = false
  }
}

async function unbind(r: DingTalkUserRow) {
  await ElMessageBox.confirm(`解除以后，下次给 ${r.nickname} 发消息时会重新按名字找；对不上就发不了。`, '解除钉钉对应', {
    confirmButtonText: '解除', cancelButtonText: '取消', type: 'warning',
  })
  await notifyApi.unbindDingTalkUser(r.userId)
  ElMessage.success('解除了')
  await loadBindings()
}

// 手动选
const pickVisible = ref(false)
const pickFor = ref<DingTalkUserRow | null>(null)
const pickForm = reactive({ dingUserId: '' })
const pickGuard = useUnsavedChanges(pickForm, pickVisible, {
  identity: () => pickFor.value?.userId ?? null,
})
const members = ref<DingTalkMember[]>([])
const membersLoading = ref(false)
const picking = ref(false)
/** 同名的排前面 */
const memberOptions = computed(() => {
  const name = pickFor.value?.nickname.replace(/\s+/g, '').toLowerCase() ?? ''
  const same = (m: DingTalkMember) => m.name.replace(/\s+/g, '').toLowerCase() === name
  return [...members.value].sort((a, b) => Number(same(b)) - Number(same(a)))
})

async function openPick(r: DingTalkUserRow) {
  pickFor.value = r
  pickForm.dingUserId = r.dingUserId ?? ''
  pickVisible.value = true
  membersLoading.value = true
  try {
    members.value = await notifyApi.dingTalkMembers()
  } catch {
    pickVisible.value = false
  } finally {
    membersLoading.value = false
  }
}

async function savePick() {
  if (!pickFor.value || !pickForm.dingUserId) {
    ElMessage.warning('选钉钉里的人')
    return
  }
  picking.value = true
  try {
    await notifyApi.bindDingTalkUser(pickFor.value.userId, pickForm.dingUserId)
    pickVisible.value = false
    ElMessage.success('对上了')
    await loadBindings()
  } finally {
    picking.value = false
  }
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
    void loadBindings()
    recheckRobot()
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
  void loadBindings()
  recheckRobot()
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
const { query, page, size, pageSizes, list, total, loading, error, load, search } = useTable({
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
    <PageHeader title="消息推送" sub="钉钉通知和机器人" />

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
            <span class="dim small">按名字找人：应用要开通讯录的三个读权限，通讯录权限范围选要收消息的人</span>
          </div>
        </div>
      </section>

      <section v-if="settings?.configured && robot" class="panel">
        <div class="panel-head">机器人</div>
        <div class="panel-body">
          <div class="status">
            <div class="row">
              <StatusTag :tone="ROBOT_STATE[robot.state].tone">{{ ROBOT_STATE[robot.state].label }}</StatusTag>
              <span class="dim">{{ robotText() }}</span>
            </div>
            <el-button icon="Refresh" @click="loadRobot">刷新</el-button>
          </div>
          <el-form label-position="top" class="form-grid gap" @submit.prevent>
            <el-form-item label="私聊里问数、审单">
              <el-switch v-model="robotForm.enabled" active-text="开" inactive-text="关" />
            </el-form-item>
            <el-form-item label="AI 卡片模板 ID（空着用整段文字回）">
              <el-input v-model="robotForm.cardTemplateId" maxlength="100" placeholder="钉钉卡片平台里的模板 ID，以 .schema 结尾" />
            </el-form-item>
          </el-form>
          <div class="actions">
            <el-button type="primary" :loading="savingRobot" @click="saveRobot">保存</el-button>
            <span class="dim small">先在钉钉开发者后台把机器人的消息接收模式改成 Stream 模式，再打开这里</span>
          </div>
        </div>
      </section>

      <section v-if="settings?.configured" v-loading="bindingsLoading" class="panel">
        <div class="panel-head bind-head">
          <span>钉钉里是谁</span>
          <span class="dim small">系统里的名字和钉钉里一样、两边都只有一个就对上；对不上、重名的手动选</span>
          <el-segmented v-model="todoOnly" size="small" :options="[{ label: `没对上的 ${todoCount}`, value: true }, { label: '全部', value: false }]" />
          <el-button size="small" :loading="matching" @click="matchByName">按名字对一遍</el-button>
        </div>
        <div class="panel-body">
          <el-alert v-if="bindings?.directoryError" type="warning" :closable="false" show-icon class="bind-alert"
            :title="`没取到钉钉通讯录：${bindings.directoryError}`" />
          <el-table :data="bindingRows" max-height="380" scrollbar-always-on
            :empty-text="todoOnly ? '都对上了' : '没有能收钉钉消息的账号（启用的内部账号）'">
            <el-table-column prop="nickname" label="系统里的名字" min-width="120" />
            <el-table-column prop="username" label="账号" width="120" class-name="code" />
            <el-table-column label="钉钉里的人" width="190">
              <template #default="{ row }">
                <template v-if="row.dingName">{{ row.dingName }}<span v-if="row.bind && row.bind !== 'NAME'" class="dim">（{{ DINGTALK_BIND_LABEL[row.bind as keyof typeof DINGTALK_BIND_LABEL] }}）</span></template>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="180">
              <template #default="{ row }">
                <StatusTag :tone="DINGTALK_USER_STATE[(row as DingTalkUserRow).state].tone">{{ stateText(row as DingTalkUserRow) }}</StatusTag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="120" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" :disabled="!!bindings?.directoryError" @click="openPick(row as DingTalkUserRow)">
                  {{ row.dingUserId ? '改' : '选' }}
                </el-button>
                <el-button v-if="row.dingUserId" link type="danger" @click="unbind(row as DingTalkUserRow)">解除</el-button>
              </template>
            </el-table-column>
          </el-table>
          <p v-if="bindings?.memberCount != null" class="dim small gap">应用通讯录范围里有 {{ bindings.memberCount }} 个人</p>
        </div>
      </section>

      <el-dialog v-model="pickVisible" :title="`选钉钉里的人：${pickFor?.nickname ?? ''}`" width="min(480px, 94vw)"
        :before-close="pickGuard.beforeClose">
        <el-form label-position="top" @submit.prevent>
          <el-form-item label="钉钉里的人（同名的排在前面）">
            <el-select v-model="pickForm.dingUserId" filterable :loading="membersLoading" placeholder="输名字找" style="width: 100%">
              <el-option v-for="m in memberOptions" :key="m.dingUserId" :value="m.dingUserId" :label="m.name">
                <span>{{ m.name }}</span>
                <span class="dim small option-meta">
                  {{ [m.depts.join('、'), m.boundTo.length ? `已对应 ${m.boundTo.join('、')}` : ''].filter(Boolean).join(' · ') }}
                </span>
              </el-option>
            </el-select>
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button @click="pickVisible = false">取消</el-button>
          <el-button type="primary" :loading="picking" @click="savePick">对上</el-button>
        </template>
      </el-dialog>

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
      <el-table v-loading="loading" :data="list" scrollbar-always-on>
        <el-table-column label="时间" width="150">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column prop="eventLabel" label="种类" width="110" />
        <el-table-column label="发给" width="110">
          <template #default="{ row }">{{ row.recipientName ?? '（账号查不到）' }}</template>
        </el-table-column>
        <el-table-column prop="title" label="标题" width="180" />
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
        <template #empty><TableEmpty :error="error" :text="failedOnly ? '没有发失败的消息' : '还没发过消息：钉钉配好、有单据要审、审过、被驳回，或者每天早上有预警时才发'" @retry="load" /></template>
      </el-table>
      <el-pagination v-if="!error" v-model:current-page="page" v-model:page-size="size" :page-sizes="pageSizes" :total="total"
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
.bind-head {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}
.bind-head > .dim {
  flex: 1;
  font-weight: normal;
}
.bind-alert {
  margin-bottom: 10px;
}
.option-meta {
  float: right;
  margin-left: 12px;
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
