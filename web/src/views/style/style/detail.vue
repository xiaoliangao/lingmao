<script setup lang="ts">
import { useLatestRequest } from '@/composables/useLatestRequest'
import { routeId } from '@/utils/entityId'
import { computed, nextTick, onActivated, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { styleApi } from '@/api/style'
import { techPackApi } from '@/api/techpack'
import { STYLE_STATUS, TECH_PACK_STATUS, type StyleAction, type StyleDetail, type StyleSku } from '@/types/style'
import type { FileVO } from '@/types/system'
import type { TechPackOverview } from '@/types/techpack'
import PageHeader from '@/components/PageHeader.vue'
import StatusTag from '@/components/StatusTag.vue'
import BlankState from '@/components/BlankState.vue'
import DocLogList from '@/components/DocLogList.vue'
import ImageUpload from '@/components/ImageUpload.vue'
import PriceHistory from '@/components/price/PriceHistory.vue'
import { useDict } from '@/composables/useDict'
import { useTabsStore } from '@/stores/tabs'
import { useUserStore } from '@/stores/user'
import { ApiError } from '@/utils/request'
import { nextNewPath } from '@/utils/newTab'
import { formatDate, formatDateTime, formatPrice } from '@/utils/format'
import { confirmRemove } from '@/views/basic/common'
import StyleSkusTab from './StyleSkusTab.vue'
import StyleOrdersTab from './StyleOrdersTab.vue'
import TechPackTab from './TechPackTab.vue'
import { useFieldAccess } from '@/composables/useFieldAccess'
const { canSeeProductionPrice } = useFieldAccess()

/**
 * 款式详情（/styles/:id，RFC 005 §9，原型 /styles/:code）。左边页签：基本信息、资料包、颜色尺码、需求订单、价格、操作记录；
 * 右边主图（第一个有图的颜色的，RFC 023 §12）和其他图片。设计附件去掉了（RFC 023 §10），颜色尺码页签在 StyleSkusTab。
 * 顶上的按钮按后端给的 actions 显示（状态 + 权限，后端算好的）。
 * 价格页签只有这款的加工价（RFC 006 §9），要 price:price:list，没有就不显示。
 * 资料包页签要 techpack:pack:list，需求订单页签要 order:order:list（docs/api/01 §1.1）。
 * 一款一个页签（详情路由，见 router/index.ts）：id 在这里取一次，不跟着路由变；
 * 但地址上的 ?tab=（还有资料包的 techPackId、sub）要 watch：页签留着时，别处带着参数再点进来不会重新挂载
 */
const route = useRoute()
const router = useRouter()
const tabs = useTabsStore()
const user = useUserStore()
const id = routeId(route.params.id)
const path = route.path

const classes = useDict('style_class')
const brands = useDict('brand')
const seasons = useDict('season')
const waves = useDict('wave')
const styleTags = useDict('style_tag')
const series = useDict('series')
const genders = useDict('gender')
const sources = useDict('style_source')
const standards = useDict('exec_standard')
const safety = useDict('safety_category')

const detail = ref<StyleDetail | null>(null)
const skus = ref<StyleSku[]>([])
const notFound = ref(false)
const logList = ref<InstanceType<typeof DocLogList>>()
const loadLogs = () => styleApi.logs(id)
const canEdit = computed(() => user.hasPerm('style:style:edit'))
const canRemove = computed(() => user.hasPerm('style:style:remove'))
const canSeePack = computed(() => user.hasPerm('techpack:pack:list'))
const canSeeCost = computed(() => user.hasPerm('techpack:cost:query'))
const can = (action: StyleAction) => detail.value?.actions.includes(action) ?? false

// ---------- 页签：没带 ?tab= 是基本信息（01 §1.1） ----------
const TABS = ['info', 'techpack', 'skus', 'orders', 'prices', 'logs'] as const
type TabName = (typeof TABS)[number]
const pickTab = (value: unknown): TabName | undefined => ((TABS as readonly unknown[]).includes(value) ? (value as TabName) : undefined)
const tab = ref<TabName>(pickTab(route.query.tab) ?? 'info')
watch(
  () => route.query.tab,
  (value) => {
    const name = pickTab(value)
    if (name && route.path === path) tab.value = name
  },
)

// ---------- 资料包概况：顶上的"新颜色没配料"、基本信息的"资料包核价"、"下订单"按钮都用它 ----------
const tpOverview = ref<TechPackOverview | null>(null)
const techPack = ref<InstanceType<typeof TechPackTab>>()

async function loadOverview() {
  if (!canSeePack.value) return
  try {
    tpOverview.value = await techPackApi.overview(id)
  } catch {
    tpOverview.value = null
  }
}

const unmatchedNames = computed(() => (tpOverview.value?.unmatchedColors ?? []).map((c) => c.name).join('、'))

/** 下订单：款式启用、有已生效的生产 BOM、有 order:order:add（看不到资料包的按款式上的资料包状态判断） */
/** 复制成新款（RFC 012 §5.4）：建款、建资料包两样权限都要 */
const canCopy = computed(() => user.hasPerm('style:style:add') && user.hasPerm('techpack:pack:add'))
const canOrder = computed(() => {
  const d = detail.value
  if (!d || d.status !== 'ENABLED' || !user.hasPerm('order:order:add')) return false
  const packs = tpOverview.value?.packs
  return packs ? packs.some((p) => p.status === 'EFFECTIVE') : d.techPackStatus === 'PROD'
})

/** 基本信息里的"资料包核价"：点了去那一版的核价子页签 */
async function openCost() {
  const packId = tpOverview.value?.unitCostPackId
  if (!packId) return
  tab.value = 'techpack'
  await nextTick()
  await techPack.value?.open(packId, 'cost')
}

const detailRequest = useLatestRequest()
async function load() {
  const read = detailRequest.begin()
  try {
    const [d, list] = await read.run(() => Promise.all([styleApi.get(id), styleApi.skus(id), loadOverview()]))
    if (!read.current()) return
    detail.value = d
    skus.value = list
    tabs.rename(path, `款式 ${d.code}`)
  } catch (e) {
    if (!read.current()) return
    if (e instanceof ApiError && e.code === 404) notFound.value = true
    else throw e
  }
}

onMounted(load)
// 从编辑页保存回来、从别的页签切回来：重新取一遍（第一次由上面取）
let activated = false
onActivated(() => {
  if (!activated) {
    activated = true
    return
  }
  if (!notFound.value) refresh()
})

/** 改了东西：重新取一遍，操作记录也刷新 */
async function refresh() {
  await load()
  logList.value?.reload()
}

const s = computed(() => detail.value)
const subLine = computed(() => {
  const d = s.value
  if (!d) return ''
  return [d.categoryPath, `${d.year} ${seasons.labelOf(d.season)}`, d.wave ? waves.labelOf(d.wave) : '', brands.labelOf(d.brand)]
    .filter(Boolean)
    .join(' · ')
})

/** 基本信息页签的资料，空的显示"—" */
const infoRows = computed(() => {
  const d = s.value
  if (!d) return []
  // 吊牌价在 SKU 上（RFC 023 §14）：都一样写一个数，不一样写范围
  const tag = d.tagPrice == null ? '' : d.tagPriceMax != null && d.tagPriceMax !== d.tagPrice
    ? `${formatPrice(d.tagPrice)}–${formatPrice(d.tagPriceMax)} 元` : `${formatPrice(d.tagPrice)} 元`
  return [
    ['款号', d.code],
    ['款式名称', d.name],
    ['简称', d.aliasName],
    ['大类', `${d.styleClass} ${classes.labelOf(d.styleClass)}`],
    ['品牌', brands.labelOf(d.brand)],
    ['品类', d.categoryPath],
    ['年份季节', `${d.year} ${seasons.labelOf(d.season)}`],
    ['波段', waves.labelOf(d.wave)],
    ['风格', styleTags.labelOf(d.styleTag)],
    ['系列', series.labelOf(d.series)],
    ['性别', genders.labelOf(d.gender)],
    ['来源', sources.labelOf(d.source)],
    ['设计师', d.designerName],
    ['版师', d.patternMakerName],
    ['尺码组', `${d.sizeGroupName}（${d.sizes.join(' ')}）`],
    ['吊牌价', tag],
    ['上市日期', d.launchDate ? formatDate(d.launchDate) : ''],
    ['成分', d.composition],
    ['执行标准', standards.labelOf(d.execStandard)],
    ['安全类别', safety.labelOf(d.safetyCategory)],
    ['样衣编号', d.sampleNo],
    ['资料包', TECH_PACK_STATUS[d.techPackStatus].label],
    ['建档', [d.createByName, formatDateTime(d.createTime)].filter(Boolean).join(' · ')],
    ['更新', formatDateTime(d.updateTime)],
    ['备注', d.remark],
  ].map(([label, value]) => ({ label: label as string, value: (value as string | null | undefined) || '—' }))
})
const legacy = computed(() => Object.entries(s.value?.legacyAttrs ?? {}))

// ---------- 款式本身：编辑、启用停用、删除、图片、附件 ----------
async function enable() {
  await styleApi.enable(id)
  ElMessage.success(`已启用 ${s.value!.code}`)
  refresh()
}

async function disable() {
  try {
    await ElMessageBox.confirm('停用后不能再下新订单、录新的加工价；已有的订单照常生产、回货，随时可以启用。', `停用款式 ${s.value!.code}`, {
      confirmButtonText: '停用',
      cancelButtonText: '取消',
      confirmButtonClass: 'el-button--danger',
    })
  } catch {
    return
  }
  await styleApi.disable(id)
  ElMessage.success(`已停用 ${s.value!.code}`)
  refresh()
}

async function remove() {
  const code = s.value!.code
  await confirmRemove(`删除款式 ${code}`, '删除以后连同颜色、SKU、图片、附件、操作记录一起找不回来。已经被价格档案、订单用过的删不掉，请改成停用。')
  await styleApi.remove(id)
  ElMessage.success(`已删除 ${code}`)
  await router.push('/styles')
  tabs.close(path, '/styles')
}

async function saveImages(files: FileVO[]) {
  detail.value!.images = await styleApi.replaceImages(id, files)
  logList.value?.reload()
}

/** 操作记录里款式自己的动作（新建、修改、启用、停用、导入、换图片由 DocLogList 给） */
const LOG_ACTIONS = {
  addColors: '加颜色',
  sortColors: '调颜色顺序',
  enableColor: '启用颜色',
  disableColor: '停用颜色',
  removeColor: '去掉颜色',
  generate: '生成 SKU',
  updateSku: '改 SKU',
  deleteSku: '删 SKU',
  enableSku: '启用 SKU',
  disableSku: '停用 SKU',
  files: '换附件',
}
const LOG_STATUSES = Object.fromEntries(Object.entries(STYLE_STATUS).map(([k, v]) => [k, v.label]))
</script>

<template>
  <div>
    <PageHeader :title="s ? `${s.code} ${s.name}` : '款式'" :back="{ label: '款式', to: '/styles' }">
      <template v-if="s" #title>
        <StatusTag :tone="STYLE_STATUS[s.status].tone">{{ STYLE_STATUS[s.status].label }}</StatusTag>
      </template>
      <template v-if="s" #actions>
        <el-button v-if="can('remove')" type="danger" plain @click="remove">删除</el-button>
        <el-button v-if="can('disable')" @click="disable">停用</el-button>
        <el-button v-if="canCopy" title="老款翻新换尺码号型只能换款号：带上资料、颜色、图片和生效的资料包" @click="router.push(`${nextNewPath('/styles/new')}?copyFrom=${id}`)">复制成新款</el-button>
        <el-button v-if="can('edit')" @click="router.push(`/styles/${id}/edit`)">编辑</el-button>
        <el-button v-if="can('enable')" type="primary" @click="enable">启用</el-button>
        <el-button v-if="canOrder" type="primary" @click="router.push(`${nextNewPath('/orders/new')}?styleId=${id}`)">下订单</el-button>
      </template>
    </PageHeader>

    <BlankState v-if="notFound" title="这个款式不存在，可能已经删了">
      <el-button @click="router.push('/styles')">回款式列表</el-button>
    </BlankState>

    <div v-else-if="s" class="page detail" :class="{ wide: tab === 'techpack' }">
      <div class="body">
        <div v-if="unmatchedNames" class="unmatched">
          <span>新颜色 {{ unmatchedNames }} 还没配料，订单不能下这个颜色</span>
          <el-button size="small" @click="tab = 'techpack'">去资料包</el-button>
        </div>
        <p class="sub dim">
          {{ subLine }}
          <span v-for="c in s.colors.filter((x) => x.status === 1)" :key="c.colorId" class="swatch" :title="`${c.code} ${c.name}`" :style="{ background: c.hex ?? undefined }" />
        </p>
        <el-tabs v-model="tab">
          <el-tab-pane label="基本信息" name="info">
            <dl class="props info">
              <template v-for="p in infoRows" :key="p.label">
                <dt>{{ p.label }}</dt>
                <dd v-if="p.label === '样衣编号' && s?.sampleNo && user.hasPerm('dev:sample:list')">
                  <router-link class="link code" :to="{ path: '/samples', query: { keyword: s.sampleNo } }">{{ p.value }}</router-link>
                </dd>
                <dd v-else>{{ p.value }}</dd>
              </template>
              <template v-if="canSeePack && canSeeCost">
                <dt>资料包核价</dt>
                <dd>
                  <button v-if="tpOverview?.unitCost != null" type="button" class="link-btn num" @click="openCost">
                    {{ formatPrice(tpOverview.unitCost) }} 元
                  </button>
                  <template v-else>资料包还没生效</template>
                </dd>
              </template>
              <dt>默认加工厂</dt>
              <dd>
                <router-link v-if="s.defaultFactoryId" :to="`/suppliers/${s.defaultFactoryId}`">{{ s.defaultFactoryName }}</router-link>
                <template v-else>—</template>
              </dd>
            </dl>
            <template v-if="legacy.length">
              <h4 class="sec">领猫附加属性<span class="dim">导入时带过来的，只看</span></h4>
              <dl class="props info">
                <template v-for="[k, v] in legacy" :key="k">
                  <dt>{{ k }}</dt>
                  <dd>{{ v || '—' }}</dd>
                </template>
              </dl>
            </template>
          </el-tab-pane>

          <el-tab-pane v-if="canSeePack" label="资料包" name="techpack" lazy>
            <TechPackTab
              ref="techPack"
              :style-id="id"
              :style-code="s.code"
              :style-name="s.name"
              :style-image="s.image"
              :size-group-name="s.sizeGroupName"
              :sku-count="skus.length"
              :overview="tpOverview"
              @changed="loadOverview"
              @style-changed="refresh"
            />
          </el-tab-pane>

          <el-tab-pane :label="`颜色尺码（${skus.length}）`" name="skus">
            <StyleSkusTab :style-id="id" :detail="s" :skus="skus" :can-edit="canEdit" :can-remove="canRemove" @changed="refresh" />
          </el-tab-pane>

          <el-tab-pane v-if="user.hasPerm('order:order:list')" label="需求订单" name="orders" lazy>
            <StyleOrdersTab :style-id="id" />
          </el-tab-pane>

          <el-tab-pane v-if="canSeeProductionPrice && user.hasPerm('price:price:list')" label="价格" name="prices" lazy>
            <PriceHistory :subject="{ kind: 'style', id, code: s.code, name: s.name }" />
          </el-tab-pane>

          <el-tab-pane label="操作记录" name="logs" lazy>
            <DocLogList ref="logList" :load="loadLogs" :actions="LOG_ACTIONS" :statuses="LOG_STATUSES" />
          </el-tab-pane>
        </el-tabs>
      </div>

      <!-- 资料包页签不出右边这栏：物料清单要整宽（RFC 030），主图在物料清单右上的料卡里有 -->
      <aside v-show="tab !== 'techpack'" class="aside">
        <section class="panel">
          <div class="panel-head">主图<span class="acts dim">第一个有图的颜色的图</span></div>
          <div class="panel-body">
            <el-image v-if="s.image" class="main-image" :src="s.image.url" :alt="s.image.name" fit="contain" :preview-src-list="[s.image.url]" preview-teleported />
            <p v-else class="dim">还没有：在「颜色尺码」里给颜色传图</p>
          </div>
        </section>
        <section class="panel">
          <div class="panel-head">其他图片<span class="acts dim">背面、细节图，不是主图</span></div>
          <div class="panel-body">
            <ImageUpload :model-value="s.images" :max="20" :disabled="!canEdit" :save="saveImages" />
          </div>
        </section>
      </aside>
    </div>
  </div>
</template>

<style scoped>
/* 已生效的生产 BOM 里有颜色没配料（款式后来加的颜色）：顶上黄条 */
.unmatched {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
  margin-bottom: 10px;
  font-size: 13px;
  color: var(--lm-pending-text);
  background: var(--lm-pending-bg);
  border: 1px solid var(--lm-pending-line);
  border-radius: var(--lm-radius);
}

.link-btn {
  padding: 0;
  font: inherit;
  color: var(--lm-accent);
  cursor: pointer;
  background: none;
  border: none;
}

.link-btn:hover {
  text-decoration: underline;
}

/* 详情页：左边主体（页签），右边一栏图片、附件。窄屏上下排（和物料详情一样） */
.detail {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 300px;
  gap: 20px;
  align-items: start;
}

.detail.wide {
  grid-template-columns: minmax(0, 1fr);
}

@media (max-width: 1280px) {
  .detail {
    grid-template-columns: minmax(0, 1fr);
  }
}

.sub {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  margin: 0 0 6px;
  font-size: 13px;
}

.sub .swatch:first-of-type {
  margin-left: 6px;
}

.aside {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.props {
  display: grid;
  grid-template-columns: 84px minmax(0, 1fr);
  gap: 8px 12px;
  margin: 0;
  font-size: 13px;
}

.props.info {
  grid-template-columns: 84px minmax(0, 1fr) 84px minmax(0, 1fr);
  max-width: 880px;
}

.props dt {
  color: var(--lm-muted);
}

.props dd {
  margin: 0;
  overflow-wrap: anywhere;
}

.sec {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin: 18px 0 10px;
  font-size: 13px;
  font-weight: 600;
}

.sec:first-child {
  margin-top: 4px;
}

.sec .dim {
  font-size: 12px;
  font-weight: 400;
}

.main-image {
  display: block;
  width: 100%;
  max-height: 260px;
  border-radius: var(--lm-radius);
}

.swatch {
  flex: none;
  width: 14px;
  height: 14px;
  border: 1px solid var(--lm-line);
  border-radius: 3px;
}

@media (max-width: 768px) {
  .props.info {
    grid-template-columns: 84px minmax(0, 1fr);
  }
}
</style>
