<script setup lang="ts">
import { computed, onActivated, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { sampleApi } from '@/api/sample'
import BlankState from '@/components/BlankState.vue'
import DocLogList from '@/components/DocLogList.vue'
import ImageUpload from '@/components/ImageUpload.vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import { promptReason } from '@/components/doc/docUtils'
import { useDict } from '@/composables/useDict'
import { useLatestRequest } from '@/composables/useLatestRequest'
import { useTabsStore } from '@/stores/tabs'
import type { DocLog } from '@/types/biz'
import { SAMPLE_LOG_ACTION, SAMPLE_STATUS, type SampleAction, type SampleDetail, type SampleStyle } from '@/types/sample'
import { STYLE_STATUS } from '@/types/style'
import type { FileVO } from '@/types/system'
import { confirmRemove } from '@/views/basic/common'
import { routeId } from '@/utils/entityId'
import { formatDate, formatDateTime } from '@/utils/format'
import { ApiError } from '@/utils/request'
import SampleFormDialog from './SampleFormDialog.vue'

/**
 * 样衣详情（/samples/:id，RFC 021）：基础信息、图片、颜色、转出的款式、操作记录。
 * 「转成款式」打开"新建款式"表单（/styles/new?fromSample=id），样衣的信息预填好，开发补大类、款号再保存；能转几次（Q06）
 */
const route = useRoute()
const router = useRouter()
const tabs = useTabsStore()
const path = route.path
const id = routeId(route.params.id)
const brands = useDict('brand')
const seasons = useDict('season')
const waves = useDict('wave')
const sources = useDict('style_source')

const detail = ref<SampleDetail | null>(null)
const notFound = ref(false)
const logRef = ref<InstanceType<typeof DocLogList>>()
const formRef = ref<InstanceType<typeof SampleFormDialog>>()
const can = (a: SampleAction) => detail.value?.actions.includes(a) ?? false

const reader = useLatestRequest()
async function load() {
  const read = reader.begin()
  try {
    const d = await read.run(() => sampleApi.get(id))
    if (!read.current()) return
    detail.value = d
    tabs.rename(path, d.code)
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
const LOG_STATUSES = Object.fromEntries(Object.entries(SAMPLE_STATUS).map(([k, v]) => [k, v.label]))

async function saveImages(files: FileVO[]) {
  detail.value!.images = await sampleApi.replaceImages(id, files)
  await load()
}

function convert() {
  void router.push(`/styles/new?fromSample=${id}`)
}

async function eliminate() {
  const d = detail.value!
  const reason = await promptReason(`淘汰样衣 ${d.code}`, '为什么不要了，如：面料成本太高', '淘汰')
  if (!reason) return
  await sampleApi.eliminate(id, { version: d.version, reason })
  ElMessage.success(d.styleCount ? '淘汰了；已经转出的款式不受影响' : '淘汰了')
  await load()
}

async function restore() {
  const d = detail.value!
  const reason = await promptReason(`恢复样衣 ${d.code}`, '为什么又要了（选填）', '恢复', false)
  if (reason === null) return
  await sampleApi.restore(id, { version: d.version, reason })
  ElMessage.success('恢复了')
  await load()
}

async function remove() {
  const d = detail.value!
  await confirmRemove(`删除样衣 ${d.code}`, '删除后找不回来，图片和操作记录一起删掉。只是不做了的话，用「淘汰」留着记录。')
  await sampleApi.remove(id)
  ElMessage.success(`已删除 ${d.code}`)
  await router.push('/samples')
  tabs.close(path, '/samples')
}

const props = computed(() => {
  const d = detail.value
  if (!d) return []
  return [
    ['品牌', brands.labelOf(d.brand)],
    ['品类', d.categoryName],
    ['年份季节', `${d.year} ${seasons.labelOf(d.season)}`],
    ['波段', d.wave ? waves.labelOf(d.wave) : '—'],
    ['来源', sources.labelOf(d.source)],
    ['设计师', d.designerName ?? '—'],
    ['版师', d.patternMakerName ?? '—'],
    ['打样工厂', d.sampleFactoryName ?? '—'],
    ['打样日期', d.sampleDate ? formatDate(d.sampleDate) : '—'],
    ['尺码组', d.sizeGroupName ?? '还没定'],
  ] as [string, string][]
})
</script>

<template>
  <div>
    <PageHeader :title="detail?.code ?? '样衣'" :sub="detail?.name" :back="{ label: '样衣', to: '/samples' }">
      <template v-if="detail" #title>
        <StatusTag :tone="SAMPLE_STATUS[detail.status].tone">{{ SAMPLE_STATUS[detail.status].label }}</StatusTag>
      </template>
      <template v-if="detail" #actions>
        <el-button v-if="can('delete')" @click="remove">删除</el-button>
        <el-button v-if="can('eliminate')" @click="eliminate">淘汰</el-button>
        <el-button v-if="can('restore')" @click="restore">恢复开发</el-button>
        <el-button v-if="can('edit')" @click="formRef?.open(detail)">修改</el-button>
        <el-button v-if="can('convert')" type="primary" @click="convert">{{ detail.styleCount ? '再转一个款' : '转成款式' }}</el-button>
      </template>
    </PageHeader>

    <BlankState v-if="notFound" title="这个样衣不存在，可能不在你的范围里">
      <el-button @click="router.push('/samples')">回列表</el-button>
    </BlankState>

    <div v-else-if="detail" class="page detail">
      <div class="body">
        <el-alert v-if="detail.status === 'ELIMINATED'" type="info" :closable="false" show-icon class="banner"
          :title="`已淘汰：${detail.eliminateReason}`" />

        <section class="block">
          <div class="block-head">图片</div>
          <ImageUpload :model-value="detail.images" :max="20" :disabled="!can('edit')" :save="saveImages" />
        </section>

        <section class="block">
          <div class="block-head">基础信息</div>
          <dl class="doc-props grid">
            <template v-for="[k, v] in props" :key="k">
              <dt>{{ k }}</dt>
              <dd>{{ v }}</dd>
            </template>
            <dt>颜色</dt>
            <dd>
              <template v-if="detail.colors.length">
                <span v-for="c in detail.colors" :key="c.colorId" class="chip" :class="{ off: c.status !== 1 }"
                  :title="c.status !== 1 ? '颜色已停用，转款时不带' : ''">{{ c.code }} {{ c.name }}</span>
              </template>
              <span v-else class="dim">还没定</span>
            </dd>
            <dt>面料说明</dt>
            <dd>{{ detail.fabricDesc ?? '—' }}</dd>
            <dt>备注</dt>
            <dd class="pre">{{ detail.remark ?? '—' }}</dd>
          </dl>
        </section>

        <section class="block">
          <div class="block-head">转出的款式</div>
          <el-table :data="detail.styles" row-key="styleId" row-class-name="clickable"
            :empty-text="can('convert') ? '还没转过：定下来以后点右上角「转成款式」' : '还没转过款式'"
            @row-click="(row: SampleStyle) => router.push(`/styles/${row.styleId}`)">
            <el-table-column label="款号" prop="code" width="150" class-name="code" />
            <el-table-column label="名称" prop="name" min-width="160" />
            <el-table-column label="转款" min-width="180">
              <template #default="{ row }">{{ (row as SampleStyle).createByName ?? '—' }} <span class="dim">{{ formatDateTime((row as SampleStyle).createTime) }}</span></template>
            </el-table-column>
            <el-table-column label="款式状态" width="104">
              <template #default="{ row }">
                <StatusTag :tone="STYLE_STATUS[(row as SampleStyle).status].tone">{{ STYLE_STATUS[(row as SampleStyle).status].label }}</StatusTag>
              </template>
            </el-table-column>
          </el-table>
        </section>
      </div>

      <aside class="doc-aside">
        <section class="panel">
          <div class="panel-head">档案</div>
          <div class="panel-body">
            <dl class="doc-props">
              <dt>建档</dt>
              <dd>{{ detail.createByName ?? '—' }} · {{ formatDateTime(detail.createTime) }}</dd>
              <dt>转出</dt>
              <dd>{{ detail.styleCount ? `${detail.styleCount} 个款` : '—' }}</dd>
            </dl>
          </div>
        </section>
        <section class="panel">
          <div class="panel-head">操作记录</div>
          <div class="panel-body">
            <DocLogList ref="logRef" :load="loadLogs" :actions="SAMPLE_LOG_ACTION" :statuses="LOG_STATUSES" />
          </div>
        </section>
      </aside>
    </div>

    <SampleFormDialog ref="formRef" @saved="load" />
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
  margin-bottom: 8px;
  font-weight: 600;
}

.grid {
  grid-template-columns: 80px minmax(0, 1fr) 80px minmax(0, 1fr);
}

.chip {
  display: inline-block;
  padding: 0 8px;
  margin: 0 6px 4px 0;
  line-height: 22px;
  border: 1px solid var(--lm-line-soft);
  border-radius: var(--lm-radius-sm);
}

.chip.off {
  color: var(--lm-muted);
  text-decoration: line-through;
}

.pre {
  white-space: pre-wrap;
}
</style>
