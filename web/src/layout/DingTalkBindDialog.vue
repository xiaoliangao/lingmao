<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { myDingTalkApi } from '@/api/notify'
import type { DingTalkBindCode, MyDingTalk } from '@/types/notify'
import { DINGTALK_BIND_LABEL } from '@/types/notify'

// 绑定钉钉（RFC 035 §3.2）：打开就拿一个 6 位数字，本人在钉钉里私聊发给机器人；这里每 3 秒问一次绑好没有。
// 本人确认过的（CONFIRMED）机器人才认：能在钉钉里问数、审单。按名字、手动对上的只收通知，这里提示再确认一下
const visible = defineModel<boolean>({ required: true })

const POLL_MS = 3000

const mine = ref<MyDingTalk | null>(null)
const code = ref<DingTalkBindCode | null>(null)
const loading = ref(false)
const busy = ref(false)
const now = ref(Date.now())
let timer: ReturnType<typeof setInterval> | null = null
/** 每开一次对话框加 1，关掉也加 1：关了以后才回来的请求（拿数字、轮询）一律不要 */
let session = 0
/** 拿数字的请求编号：连着要了几次，只认最后一次（前面的在后端已经作废了） */
let codeSeq = 0
let polling = false

const confirmed = computed(() => mine.value?.bind === 'CONFIRMED')
const expired = computed(() => code.value !== null && new Date(code.value.expiresAt).getTime() <= now.value)
const minutesLeft = computed(() => {
  if (!code.value) return 0
  return Math.max(1, Math.ceil((new Date(code.value.expiresAt).getTime() - now.value) / 60000))
})

async function onOpen() {
  const s = ++session
  loading.value = true
  try {
    const m = await myDingTalkApi.get()
    if (s !== session) return
    mine.value = m
    if (m.robotEnabled && m.bind !== 'CONFIRMED') await newCode()
  } finally {
    if (s === session) loading.value = false
  }
  if (s === session && !confirmed.value) start()
}

async function newCode() {
  const s = session
  const seq = ++codeSeq
  busy.value = true
  try {
    const c = await myDingTalkApi.code()
    if (s !== session || seq !== codeSeq) return
    code.value = c
    now.value = Date.now()
    if (!timer) start()
  } finally {
    if (seq === codeSeq) busy.value = false
  }
}

function start() {
  stop()
  const s = session
  timer = setInterval(async () => {
    now.value = Date.now()
    if (s !== session) return stop()
    if (polling || confirmed.value || !code.value || expired.value) return
    polling = true
    try {
      const v = await myDingTalkApi.get()
      if (s !== session || v.bind !== 'CONFIRMED') return
      mine.value = v
      code.value = null
      stop()
      ElMessage.success('钉钉绑好了')
    } catch {
      // 网络抖一下不管，下一轮再问
    } finally {
      polling = false
    }
  }, POLL_MS)
}

function stop() {
  if (timer) clearInterval(timer)
  timer = null
}

async function unbind() {
  await ElMessageBox.confirm('解绑以后，钉钉机器人不再认你：不能在钉钉里问数、审单。', '解绑钉钉', {
    confirmButtonText: '解绑',
    cancelButtonText: '取消',
    type: 'warning',
  })
  const s = session
  busy.value = true
  try {
    await myDingTalkApi.unbind()
    ElMessage.success('解绑了')
    const m = await myDingTalkApi.get()
    if (s !== session) return
    mine.value = m
  } finally {
    busy.value = false
  }
  if (mine.value?.robotEnabled) await newCode()
}

function onClosed() {
  session++
  stop()
  code.value = null
  mine.value = null
  loading.value = false
  busy.value = false
}

onBeforeUnmount(stop)
</script>

<template>
  <el-dialog v-model="visible" title="绑定钉钉" width="min(440px, 94vw)" @open="onOpen" @closed="onClosed">
    <div v-loading="loading" class="bind">
      <template v-if="mine && confirmed">
        <p class="state">已绑定：钉钉里的 <strong>{{ mine.dingName || '本人' }}</strong></p>
        <p class="dim">在钉钉里和机器人私聊：回「待审」看等你审的单，或者直接问数据。</p>
      </template>
      <template v-else-if="mine && !mine.robotEnabled">
        <p class="state">管理员还没开钉钉机器人，现在绑不了。</p>
      </template>
      <template v-else-if="mine">
        <p v-if="mine.bind" class="dim">
          现在{{ DINGTALK_BIND_LABEL[mine.bind] }}对上了钉钉里的「{{ mine.dingName }}」，只收通知；确认一下就能在钉钉里问数、审单。
        </p>
        <p>在钉钉里打开机器人的私聊，把这 6 位数字发给它：</p>
        <div v-if="code && !expired" class="code" aria-live="polite">{{ code.code }}</div>
        <p v-if="code && !expired" class="dim">{{ minutesLeft }} 分钟内有效，绑好了这里会自动显示。</p>
        <p v-else-if="code" class="state">数字过期了。</p>
      </template>
    </div>
    <template #footer>
      <el-button v-if="confirmed" :loading="busy" @click="unbind">解绑</el-button>
      <el-button v-if="mine?.robotEnabled && !confirmed && expired" :loading="busy" @click="newCode">换一个数字</el-button>
      <el-button type="primary" @click="visible = false">好</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.bind {
  min-height: 96px;
}
.bind p {
  margin: 0 0 10px;
  line-height: 1.6;
}
.state {
  color: var(--lm-ink);
}
.dim {
  color: var(--lm-muted);
  font-size: 13px;
}
.code {
  margin: 4px 0 12px;
  font-family: var(--lm-font-mono);
  font-size: 32px;
  font-weight: 600;
  letter-spacing: 8px;
  color: var(--lm-ink);
  text-align: center;
  user-select: all;
}
</style>
