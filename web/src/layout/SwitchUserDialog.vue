<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessageBox } from 'element-plus'
import { authApi } from '@/api/auth'
import { useTabsStore } from '@/stores/tabs'
import type { TrialAccount } from '@/types/system'
import { setToken } from '@/utils/token'

// 试用环境的「切换账号」（后端 TrialAccountService）：一个人测完整条流程要在业务、主管、理单、经理之间来回换
// （自己建的单不能自己审），不用每次退出再输密码。只列测试账号；换了以后整页重新载入，菜单、权限、页签都按新账号来。
// 入口在侧边栏底下的用户菜单里，features.switchUser 为 true 才出（正式环境不出）
const visible = defineModel<boolean>({ required: true })

const tabs = useTabsStore()
const list = ref<TrialAccount[]>([])
const loading = ref(false)
/** 列表没取到（网络断了、超时）：和"还没有测试账号"分开说，不然像是账号没建 */
const failed = ref(false)
const keyword = ref('')
const switching = ref<string | null>(null)

const shown = computed(() => {
  const k = keyword.value.trim().toLowerCase()
  if (!k) return list.value
  return list.value.filter((a) => [a.nickname, a.username, ...a.roles].some((t) => t?.toLowerCase().includes(k)))
})

watch(visible, async (open) => {
  if (!open) return
  keyword.value = ''
  loading.value = true
  failed.value = false
  try {
    list.value = await authApi.trialAccounts()
  } catch {
    list.value = []
    failed.value = true
  } finally {
    loading.value = false
  }
})

const emptyText = computed(() => {
  if (loading.value) return ' '
  if (failed.value) return '没取到账号列表，关掉再打开试一次'
  return list.value.length ? '没有对得上的账号' : '还没有测试账号'
})

async function switchTo(account: TrialAccount) {
  const dirty = tabs.dirtyTitles()
  if (dirty.length) {
    await ElMessageBox.confirm(`「${dirty.join('」「')}」还没保存，切换账号后就没了。`, '切换账号', {
      confirmButtonText: '还是切换',
      cancelButtonText: '先去保存',
      confirmButtonClass: 'el-button--danger',
    })
  }
  switching.value = account.id
  try {
    const token = await authApi.switchTrialAccount(account.id)
    setToken(token)
    tabs.reset()
    // 整页重新载入：菜单、权限、各页面缓存的数据都换成新账号的
    window.location.assign('/')
  } catch {
    switching.value = null
  }
}
</script>

<template>
  <el-dialog v-model="visible" title="切换账号" width="640px" append-to-body>
    <el-input v-model="keyword" placeholder="按名字、角色找" clearable class="search" />
    <el-table v-loading="loading" :data="shown" max-height="420" :empty-text="emptyText">
      <el-table-column label="名字" prop="nickname" min-width="160" />
      <el-table-column label="角色" min-width="140">
        <template #default="{ row }">{{ row.roles.join('、') || '没有角色' }}</template>
      </el-table-column>
      <el-table-column label="登录名" prop="username" class-name="code" width="150" />
      <el-table-column label="" width="96" align="right" :show-overflow-tooltip="false">
        <template #default="{ row }">
          <span v-if="row.current" class="current">现在是它</span>
          <el-button v-else link type="primary" :loading="switching === row.id" :disabled="switching !== null" @click="switchTo(row as TrialAccount)">切换</el-button>
        </template>
      </el-table-column>
    </el-table>
    <p class="hint">只在试用环境有。不用密码，换了以后页面重新载入。回到管理员要退出再登录。</p>
  </el-dialog>
</template>

<style scoped>
.search {
  margin-bottom: 12px;
}
.current {
  color: var(--lm-muted);
  font-size: 12px;
}
.hint {
  margin: 12px 0 0;
  color: var(--lm-muted);
  font-size: 12px;
}
</style>
