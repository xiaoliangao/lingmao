<script lang="ts">
import { ref as vueRef } from 'vue'
import { companyApi } from '@/api/basic'
import type { CompanyOption } from '@/types/basic'
import { sessionEpoch } from '@/utils/token'

/** 模块级：同一次会话共用一份；主体维护调 invalidateCompanyOptions 或切换账号（sessionEpoch 变化）时自动重取 */
let cache: Promise<CompanyOption[]> | null = null
let cachedEpoch = ''
const cacheVersion = vueRef(0)

function loadOptions() {
  const epoch = sessionEpoch()
  if (!cache || cachedEpoch !== epoch) {
    cachedEpoch = epoch
    cache = companyApi.options().catch((e: unknown) => {
      if (cachedEpoch === epoch) cache = null
      throw e
    })
  }
  return cache
}

export function invalidateCompanyOptions() {
  cache = null
  cacheVersion.value++
}
</script>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'

/**
 * 选主体（我方公司）：启用的主体，能搜。订单、采购单、出入库、盘点的单头用。v-model 是主体 id。
 * 单据上主体必填：新建时默认填我的默认主体（user.defaultCompanyId，登录信息里的 defaultCompany），没有就空着让人选。
 * 主体就几个，一次取全，同一次打开的页面共用一份
 *
 *   const head = reactive({ companyId: user.defaultCompanyId, … })
 *   <CompanySelect v-model="head.companyId" placeholder="选主体" />
 */
const model = defineModel<string | null>()
const emit = defineEmits<{ 'update:label': [name: string | null] }>()

const options = ref<CompanyOption[]>([])

function syncLabel() {
  const id = model.value
  emit('update:label', id ? (options.value.find((c) => c.id === id)?.shortName ?? null) : null)
}

async function refreshOptions() {
  try {
    options.value = await loadOptions()
    syncLabel()
  } catch {
    // 消息拦截器已经弹过了；下拉空着，保存时提示先选主体
  }
}

onMounted(refreshOptions)
watch(cacheVersion, refreshOptions)
watch(model, syncLabel)
</script>

<template>
  <el-select v-model="model" filterable :value-on-clear="null" @change="syncLabel">
    <el-option v-for="c in options" :key="c.id" :label="c.shortName" :value="c.id">
      <span>{{ c.shortName }}</span>
      <span class="code-tail code">{{ c.code }}</span>
    </el-option>
  </el-select>
</template>

<style scoped>
.code-tail {
  float: right;
  margin-left: 16px;
  color: var(--lm-muted);
}
</style>
