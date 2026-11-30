<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ocrApi } from '@/api/ocr'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import { useTable } from '@/composables/useTable'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { OCR_TASK_STATUS, type OcrConfig, type OcrConfigForm, type OcrTaskRow } from '@/types/ocr'
import { formatDateTime } from '@/utils/format'

/**
 * 管理后台 › 识别服务（RFC 022 §2）：只给超级管理员。
 * 填一个能看图的模型服务（OpenAI 兼容接口：地址到 /v1、Key、模型名），对账单上就能传对方的照片、PDF 识别。
 * Key 加密存，只显示后 4 位；保存不调模型，"试一下"才调一次（画一张带 4 位数的图让它认）。
 * 下面是最近的识别：几页、用量、人改了几格（看识别准不准）、失败原因
 */
const config = ref<OcrConfig | null>(null)
const form = reactive<OcrConfigForm>({ baseUrl: '', apiKey: '', model: '' })
const guard = useUnsavedChanges(form)
const saving = ref(false)
const testing = ref(false)

function fill(c: OcrConfig) {
  config.value = c
  Object.assign(form, { baseUrl: c.baseUrl ?? '', apiKey: '', model: c.model ?? '' })
  guard.markSaved()
}
onMounted(async () => fill(await ocrApi.config()))

async function save() {
  if (!form.baseUrl.trim() || !form.model.trim()) {
    ElMessage.warning('填接口地址和模型名')
    return
  }
  saving.value = true
  try {
    fill(await ocrApi.save(form))
    ElMessage.success('存好了：点「试一下」看通不通')
  } finally {
    saving.value = false
  }
}

async function test() {
  testing.value = true
  try {
    ElMessage.success({ message: await ocrApi.test(), duration: 6000 })
  } finally {
    testing.value = false
  }
}

async function clear() {
  await ElMessageBox.confirm('清掉以后对账单上不能再识别照片、PDF，只能传 Excel。', '清掉识别服务', {
    confirmButtonText: '清掉', cancelButtonText: '取消', type: 'warning',
  })
  fill(await ocrApi.clear())
  ElMessage.success('清掉了')
}

const { page, size, pageSizes, list, total, loading, search } = useTable({ fetch: ocrApi.tasks, query: {} })

const seconds = (ms: number | null) => (ms == null ? '' : `${(ms / 1000).toFixed(1)} 秒`)
const tokens = (r: OcrTaskRow) => (r.inputTokens == null ? '' : `${r.inputTokens} + ${r.outputTokens ?? 0}`)
</script>

<template>
  <div>
    <PageHeader title="识别服务" sub="对方的对账单是照片、PDF 时，交给这里配的模型认成表格，人核对后比对" />

    <div class="page">
      <section v-loading="!config" class="panel">
        <div class="panel-head">看图的模型</div>
        <div v-if="config" class="panel-body">
          <div class="row">
            <StatusTag :tone="config.configured ? 'done' : 'off'">{{ config.configured ? '已配置' : '没配置' }}</StatusTag>
            <span class="dim">
              {{ config.configured ? `${config.model}，${config.updateByName ?? ''} ${formatDateTime(config.updateTime)} 保存` : '没配的时候，对账单上只能传 Excel' }}
            </span>
          </div>
          <el-alert v-if="config.secretUnreadable" type="warning" :closable="false" show-icon class="gap"
            title="存的 Key 解不开了（换了服务器或 JWT_SECRET），重填一下再保存" />
          <el-form label-position="top" class="form-grid gap" @submit.prevent>
            <el-form-item label="接口地址（OpenAI 兼容，写到 /v1）" required class="full">
              <el-input v-model="form.baseUrl" maxlength="255" placeholder="如阿里云百炼：https://dashscope.aliyuncs.com/compatible-mode/v1" />
            </el-form-item>
            <el-form-item label="Key">
              <el-input v-model="form.apiKey" type="password" show-password autocomplete="new-password" maxlength="256"
                :placeholder="config?.keyHint && !config.secretUnreadable ? `已存 ${config.keyHint}，不改就空着` : '模型服务给的 API Key'" />
            </el-form-item>
            <el-form-item label="模型名（要能看图）" required>
              <el-input v-model="form.model" maxlength="64" placeholder="如 qwen-vl-max、qwen3-vl-plus" />
            </el-form-item>
          </el-form>
          <div class="actions">
            <el-button type="primary" :loading="saving" @click="save">保存</el-button>
            <el-button :disabled="!config?.configured" :loading="testing" @click="test">试一下</el-button>
            <el-button v-if="config?.baseUrl" @click="clear">清掉</el-button>
            <span class="dim small">照片会发给这个服务；按量计费的服务每识别一页都要花钱</span>
          </div>
        </div>
      </section>

      <div class="list-head">
        <h3>最近的识别</h3>
        <el-button icon="Refresh" :loading="loading" @click="search">刷新</el-button>
      </div>
      <el-table v-loading="loading" :data="list" scrollbar-always-on empty-text="还没识别过：对账单详情里点「识别照片、PDF」才有">
        <el-table-column label="时间" width="150">
          <template #default="{ row }">{{ formatDateTime(row.createTime) }}</template>
        </el-table-column>
        <el-table-column label="对账单" width="150" class-name="code">
          <template #default="{ row }">
            <router-link class="link" :to="`/statements/${row.statementId}`">{{ row.statementNo }}</router-link>
          </template>
        </el-table-column>
        <el-table-column prop="partnerName" label="供应商" min-width="140" />
        <el-table-column prop="createByName" label="谁识别的" width="100" />
        <el-table-column prop="pages" label="页数" width="70" class-name="num" align="right" />
        <el-table-column label="用量（输入 + 输出 token）" width="190" class-name="num" align="right">
          <template #default="{ row }">{{ tokens(row as OcrTaskRow) }}</template>
        </el-table-column>
        <el-table-column label="用时" width="90" class-name="num" align="right">
          <template #default="{ row }">{{ seconds(row.durationMs) }}</template>
        </el-table-column>
        <el-table-column label="人改了几格" width="100" class-name="num" align="right">
          <template #default="{ row }">{{ row.editedCells ?? '' }}</template>
        </el-table-column>
        <el-table-column label="失败原因" min-width="200">
          <template #default="{ row }">{{ row.error ?? '' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="130" fixed="right">
          <template #default="{ row }">
            <StatusTag :tone="OCR_TASK_STATUS[(row as OcrTaskRow).status].tone">{{ OCR_TASK_STATUS[(row as OcrTaskRow).status].label }}</StatusTag>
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
.row {
  display: flex;
  align-items: center;
  gap: 10px;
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
