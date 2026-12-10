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
const now = ref(Date.now())
let timer: ReturnType<typeof setInterval> | null = null

const confirmed = computed(() => mine.value?.bind === 'CONFIRMED')
const expired = computed(() => code.value !== null && new Date(code.value.expiresAt).getTime() <= now.value)
const minutesLeft = computed(() => {
  if (!code.value) return 0
  return Math.max(1, Math.ceil((new Date(code.value.expiresAt).getTime() - now.value) / 60000))
})

async function onOpen() {
  loading.value = true
  try {
    mine.value = await myDingTalkApi.get()
    if (mine.value.robotEnabled && !confirmed.value) {
      await newCode()
    }
  } finally {
    loading.value = false
  }
  start()
}

async function newCode() {
  code.value = await myDingTalkApi.code()
  now.value = Date.now()
}

function start() {
  stop()
  timer = setInterval(async () => {
    now.value = Date.now()
    if (confirmed.value || !code.value || expired.value) return
    try {
      const v = await myDingTalkApi.get()
      if (v.bind === 'CONFIRMED') {
        mine.value = v
        code.value = null
        ElMessage.success('钉钉绑好了')
      }
    } catch {
      // 网络抖一下不管，下一轮再问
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
  await myDingTalkApi.unbind()
  ElMessage.success('解绑了')
  mine.value = await myDingTalkApi.get()
  if (mine.value.robotEnabled) await newCode()
}

function onClosed() {
  stop()
  code.value = null
  mine.value = null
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
      <el-button v-if="confirmed" @click="unbind">解绑</el-button>
      <el-button v-if="mine?.robotEnabled && !confirmed && expired" @click="newCode">换一个数字</el-button>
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
  color: var(--text-1);
}
.dim {
  color: var(--text-2);
  font-size: 13px;
}
.code {
  margin: 4px 0 12px;
  font-family: var(--font-mono);
  font-size: 32px;
  font-weight: 600;
  letter-spacing: 8px;
  color: var(--text-1);
  text-align: center;
  user-select: all;
}
</style>
