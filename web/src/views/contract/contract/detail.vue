<script setup lang="ts">
import { computed, onActivated, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { contractApi as contractApiBase } from '@/api/contract'
import BlankState from '@/components/BlankState.vue'
import DocLogList from '@/components/DocLogList.vue'
import ExcelPreviewDialog from '@/components/ExcelPreviewDialog.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import DocAttachments from '@/components/doc/DocAttachments.vue'
import { promptReason, reloadOnConflict, todayStr } from '@/components/doc/docUtils'
import { useLatestRequest } from '@/composables/useLatestRequest'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import type { DocLog } from '@/types/biz'
import { CONTRACT_LOG_ACTION, CONTRACT_SOURCE, CONTRACT_STATUS, type ContractDetail } from '@/types/contract'
import type { ExcelBook } from '@/types/techpack'
import type { FileVO } from '@/types/system'
import { bindCompanyApi } from '@/utils/companyScope'
import { routeId } from '@/utils/entityId'
import { formatDate, formatDateTime, formatMoney } from '@/utils/format'
import { ApiError } from '@/utils/request'

/**
 * 合同详情（/contracts/:id，RFC 020，PRD §6.11.2）。
 * - 页头：看全文（生成的 Excel 在页面里画出来）、下载 Excel、上传签回件、作废
 * - 正文：每个占位符填的值（生成那一刻的快照，以后模板、供应商资料再改也不变）、明细表、待手填项
 * - 右边：合同信息、签回件、操作记录
 */
const route = useRoute()
const router = useRouter()
const id = routeId(route.params.id)

const detail = ref<ContractDetail | null>(null)
// 签回、作废是写接口：不是自己生成的合同，后端要按来源单据核对主体（X-Company-Id），不带就 400
const contractApi = bindCompanyApi(contractApiBase, () => detail.value?.companyId)
const notFound = ref(false)
const logRef = ref<InstanceType<typeof DocLogList>>()
const can = (a: 'sign' | 'void') => detail.value?.actions.includes(a) ?? false

const reader = useLatestRequest()
async function load() {
  const read = reader.begin()
  try {
    const d = await read.run(() => contractApi.get(id))
    if (!read.current()) return
    detail.value = d
    void logRef.value?.reload?.()
  } catch (e) {
    if (e instanceof ApiError && e.code === 404) notFound.value = true
    else throw e
  }
}
onMounted(load)
let mounted = false
onActivated(() => {
  if (mounted) void load()
  mounted = true
})

const loadLogs = (): Promise<DocLog[]> => Promise.resolve(detail.value?.logs ?? [])
const loadExcel = (): Promise<ExcelBook> => contractApi.excel(id)
const previewing = ref(false)

const headerSub = computed(() => {
  const d = detail.value
  if (!d) return ''
  return `${CONTRACT_SOURCE[d.sourceType].label} · ${d.supplierName} · ${d.sourceNo}`
})
const sourceLink = computed(() => {
  const d = detail.value
  if (!d) return ''
  return d.sourceType === 'PURCHASE_ORDER' ? `/purchases/${d.sourceId}` : `/production/${d.sourceId}`
})
const valueRows = computed(() => Object.entries(detail.value?.values ?? {}).map(([name, value]) => ({ name, value })))

// ---------- 签回 ----------
const signVisible = ref(false)
const signForm = ref({ files: [] as FileVO[], signedDate: '' })
const signGuard = useUnsavedChanges(signForm, signVisible)
const signing = ref(false)

function openSign() {
  const d = detail.value!
  signForm.value = {
    files: d.signedFiles.map((f) => ({ url: f.url, thumbUrl: f.thumbUrl, name: f.name, size: f.size })),
    signedDate: d.signedDate ?? todayStr(),
  }
  signVisible.value = true
}

async function sign() {
  if (!(await signGuard.waitForUploads())) return
  if (!signForm.value.files.length) {
    ElMessage.warning('先传签回件')
    return
  }
  signing.value = true
  try {
    await contractApi.sign(id, { version: detail.value!.version, files: signForm.value.files, signedDate: signForm.value.signedDate || undefined })
    ElMessage.success(detail.value!.status === 'WAIT_SIGN' ? '合同已签回' : '签回件换好了')
    signGuard.markSaved()
    signVisible.value = false
    await load()
  } catch (e) {
    if (!reloadOnConflict(e, () => { signGuard.markSaved(); signVisible.value = false; void load() })) throw e
  } finally {
    signing.value = false
  }
}

// ---------- 作废 ----------
async function voidIt() {
  const d = detail.value!
  const reason = await promptReason(`作废合同 ${d.no}`, '为什么作废，如：数量改了要重出', '作废')
  if (!reason) return
  await contractApi.void(id, { version: d.version, reason })
  ElMessage.success(`作废了；要重出，到 ${d.sourceNo} 上点「生成合同」`)
  await load()
}

const futureDate = (date: Date) => date.getTime() > Date.now()
</script>

<template>
  <div>
    <PageHeader :title="detail?.no ?? '合同'" :sub="headerSub" :back="{ label: '合同', to: '/contracts' }">
      <template v-if="detail" #title>
        <StatusTag :tone="CONTRACT_STATUS[detail.status].tone">{{ CONTRACT_STATUS[detail.status].label }}</StatusTag>
      </template>
      <template v-if="detail" #actions>
        <el-button v-if="can('void')" @click="voidIt">作废</el-button>
        <el-button icon="View" @click="previewing = true">看全文</el-button>
        <a class="el-button" :href="detail.fileUrl" :download="detail.fileName"><el-icon><Download /></el-icon><span>下载 Excel</span></a>
        <el-button v-if="can('sign')" type="primary" icon="Upload" @click="openSign">{{ detail.status === 'SIGNED' ? '换签回件' : '上传签回件' }}</el-button>
      </template>
    </PageHeader>

    <BlankState v-if="notFound" title="这份合同不存在，可能不在你的范围里">
      <el-button @click="router.push('/contracts')">回列表</el-button>
    </BlankState>

    <div v-else-if="detail" class="page detail">
      <div class="body">
        <el-alert v-if="detail.status === 'VOIDED'" type="error" :closable="false" show-icon class="banner"
          :title="`${detail.voidByName ?? ''} ${formatDateTime(detail.voidTime)} 作废：${detail.voidReason}`" />
        <el-alert v-else-if="detail.missing.length" type="warning" :closable="false" show-icon class="banner"
          :title="`待手填：${detail.missing.join('、')}（系统里没有这几项，打印出来手写，或者补好资料后作废重出）`" />

        <section class="block">
          <div class="block-head"><span>填进合同的内容</span><span class="dim small">生成那一刻的数，以后改模板、改供应商资料都不变</span></div>
          <el-table :data="valueRows" row-key="name" :show-overflow-tooltip="false" empty-text="模板里没写占位符">
            <el-table-column label="占位符" width="150">
              <template #default="{ row }"><span class="code">{{ row.name }}</span></template>
            </el-table-column>
            <el-table-column label="填的值">
              <template #default="{ row }">
                <span v-if="row.value" class="pre">{{ row.value }}</span><span v-else class="warn-text">留空，手填</span>
              </template>
            </el-table-column>
          </el-table>
        </section>

        <section v-if="detail.detail" class="block">
          <div class="block-head"><span>明细</span></div>
          <el-table :data="detail.detail.rows" scrollbar-always-on>
            <el-table-column v-for="(h, i) in detail.detail.headers" :key="i" :label="h" :min-width="detail.detail.formats[i] ? 90 : 110"
              :class-name="detail.detail.formats[i] ? 'num' : ''" :align="detail.detail.formats[i] ? 'right' : 'left'">
              <template #default="{ row }">{{ (row as string[])[i] }}</template>
            </el-table-column>
          </el-table>
          <div class="total">
            <span v-for="(t, i) in detail.detail.total" :key="i" :class="{ num: !!detail.detail.formats[i] }">{{ t }}</span>
          </div>
        </section>

        <section class="block">
          <div class="block-head"><span>操作记录</span></div>
        <DocLogList ref="logRef" :load="loadLogs" :actions="CONTRACT_LOG_ACTION"
          :statuses="{ WAIT_SIGN: '待签回', SIGNED: '已签回', VOIDED: '已作废' }" />
        </section>
      </div>

      <aside class="doc-aside">
        <section class="panel">
          <div class="panel-head">合同信息</div>
          <div class="panel-body">
            <dl class="doc-props">
              <dt>类型</dt>
              <dd>{{ CONTRACT_SOURCE[detail.sourceType].label }}</dd>
              <dt>甲方</dt>
              <dd>{{ detail.companyName }}</dd>
              <dt>乙方</dt>
              <dd><router-link class="link" :to="`/suppliers/${detail.supplierId}`">{{ detail.supplierName }}</router-link></dd>
              <dt>来源单据</dt>
              <dd><router-link class="link code" :to="sourceLink">{{ detail.sourceNo }}</router-link></dd>
              <dt>金额</dt>
              <dd class="num">{{ detail.amount == null ? '—' : formatMoney(detail.amount) }}</dd>
              <dt>模板</dt>
              <dd>{{ detail.templateName }} V{{ detail.templateVersionNo }}</dd>
              <dt>签订日期</dt>
              <dd class="num">{{ formatDate(detail.signDate) }}</dd>
              <dt>生成</dt>
              <dd>{{ detail.createByName ?? '—' }} · {{ formatDateTime(detail.createTime) }}</dd>
              <dt>签回</dt>
              <dd>{{ detail.signedDate ? `${detail.signedByName ?? ''} · ${formatDate(detail.signedDate)}` : '—' }}</dd>
            </dl>
          </div>
        </section>

        <section class="panel">
          <div class="panel-head">签回件</div>
          <div class="panel-body">
            <a v-for="f in detail.signedFiles" :key="f.id" class="link file" :href="f.url" target="_blank" rel="noopener">{{ f.name }}</a>
            <span v-if="!detail.signedFiles.length" class="dim small">
              {{ detail.status === 'WAIT_SIGN' ? '下载 Excel 打印盖章，对方签回后点「上传签回件」' : '没有签回件' }}
            </span>
          </div>
        </section>

      </aside>
    </div>

    <ExcelPreviewDialog v-if="detail" v-model="previewing" :title="`${detail.no} ${detail.templateName}`" :load="loadExcel" :download-url="detail.fileUrl" />

    <el-dialog v-model="signVisible" :title="`上传签回件：${detail?.no ?? ''}`" width="min(560px, 94vw)" :before-close="signGuard.beforeClose">
      <el-form label-position="top">
        <el-form-item label="签回件（双方盖章的扫描件、照片、PDF）">
          <DocAttachments v-model="signForm.files" />
        </el-form-item>
        <el-form-item label="签回日期">
          <el-date-picker v-model="signForm.signedDate" value-format="YYYY-MM-DD" :disabled-date="futureDate" :clearable="false" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="signVisible = false">取消</el-button>
        <el-button type="primary" :loading="signing" @click="sign">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.detail {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 300px;
  gap: 20px;
  align-items: start;
}

@media (max-width: 1200px) {
  .detail {
    grid-template-columns: minmax(0, 1fr);
  }
}

.body {
  min-width: 0;
}

.banner {
  margin-bottom: 12px;
}

.block {
  margin-bottom: 20px;
}

.block-head {
  display: flex;
  gap: 12px;
  align-items: baseline;
  margin-bottom: 8px;
  font-weight: 600;
}

.block-head .small {
  font-weight: 400;
}

.small {
  font-size: 11.5px;
}

.pre {
  white-space: pre-wrap;
}

.total {
  display: flex;
  justify-content: flex-end;
  gap: 18px;
  padding: 8px 12px;
  font-weight: 600;
  border-bottom: 1px solid var(--lm-line-soft);
}

.file {
  display: block;
  line-height: 1.9;
}

.warn-text {
  color: var(--lm-pending-text);
}
</style>
