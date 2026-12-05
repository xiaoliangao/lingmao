<script setup lang="ts">
import { computed, h, onMounted, reactive, ref, shallowRef } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { categoryApi, sizeGroupApi } from '@/api/basic'
import { sampleApi } from '@/api/sample'
import PageHeader from '@/components/PageHeader.vue'
import BlankState from '@/components/BlankState.vue'
import DictSelect from '@/components/DictSelect.vue'
import ImageUpload from '@/components/ImageUpload.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import UserSelect from '@/components/UserSelect.vue'
import { useDict } from '@/composables/useDict'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { useTabsStore } from '@/stores/tabs'
import { useUserStore } from '@/stores/user'
import { dictHas, inList, inTree, useLastChoices } from '@/utils/lastChoices'
import type { SizeGroup, TreeNode } from '@/types/basic'
import type { SampleForm } from '@/types/sample'
import type { FileVO } from '@/types/system'
import { businessToday } from '@/utils/businessDate'
import { routeId } from '@/utils/entityId'
import { ApiError } from '@/utils/request'
import { sizeGroupLabel } from '@/views/style/style/sizeGroupLabel'
import SampleColors, { type SampleColorDraft } from './SampleColors.vue'

/**
 * 新建、修改样衣（/samples/new、/samples/new/2、/samples/:id/edit）。RFC 023 §2 从对话框改成整页，能并排开几个新建；
 * 字段照 RFC 021 §2，去掉了打样日期、面料说明（RFC 023 §5、§8）。尺码组、颜色选填，颜色能在这个样衣上改名（§11）。
 * 新建时能带图片；修改时图片在详情页换。一个地址一个页签（router/index.ts 的 DETAIL_ROUTES）：id 在这里取一次
 */
const route = useRoute()
const router = useRouter()
const tabs = useTabsStore()
const user = useUserStore()
const sources = useDict('style_source')
const path = route.path
const id = route.params.id ? routeId(route.params.id) : null
const editing = id !== null

const thisYear = Number(businessToday().slice(0, 4))
type FormState = Omit<SampleForm, 'colors' | 'images'> & { colors: SampleColorDraft[]; images: FileVO[] }
const form = reactive<FormState>({
  name: '', brand: '', categoryId: null, year: thisYear + 1, season: '', wave: null,
  designerId: user.info?.id ?? null, patternMakerId: null, source: 'OWN', sizeGroupId: null, sampleFactoryId: null,
  sampleDate: null, remark: '', colors: [], images: [],
})
const guard = useUnsavedChanges(form)
/** 新建时沿用上次新建选的（RFC 025 §2） */
const last = useLastChoices('sample')
const REMEMBERED = ['brand', 'year', 'season', 'wave', 'categoryId', 'sizeGroupId'] as const
const names = reactive({ code: '', designer: (user.info?.nickname ?? null) as string | null, patternMaker: null as string | null,
  factory: null as string | null, category: null as string | null, sizeGroup: null as string | null })
const loaded = ref(!editing)
const notFound = ref(false)
const saving = ref(false)
const formRef = ref<FormInstance>()

const categories = shallowRef<TreeNode[]>([])
const sizeGroups = shallowRef<SizeGroup[]>([])
const categoryOptions = computed(() => {
  const map = (nodes: TreeNode[] = []): { value: string; label: string; children: unknown[] }[] =>
    nodes.map((n) => ({ value: n.id, label: n.name, children: map(n.children) }))
  const options = map(categories.value)
  const has = (nodes: { value: string; children: unknown[] }[]): boolean =>
    nodes.some((n) => n.value === form.categoryId || has(n.children as typeof nodes))
  if (form.categoryId && names.category && !has(options)) {
    options.unshift({ value: form.categoryId, label: `${names.category}（已停用）`, children: [] })
  }
  return options
})
const sizeGroupOptions = computed(() => {
  const list = sizeGroups.value.map((g) => ({ id: g.id, label: sizeGroupLabel(g) }))
  if (form.sizeGroupId && names.sizeGroup && !list.some((g) => g.id === form.sizeGroupId)) {
    list.unshift({ id: form.sizeGroupId, label: `${names.sizeGroup}（已停用）` })
  }
  return list
})
/** 样衣不收"客户来样"（TRADE 收起来了） */
const sourceOptions = computed(() => sources.enabled.value.filter((o) => o.value !== 'CUSTOMER_SAMPLE'))
const years = computed(() => [...new Set([thisYear - 1, thisYear, thisYear + 1, thisYear + 2, form.year].filter((y): y is number => !!y))].sort())

const rules: FormRules = {
  name: [{ required: true, whitespace: true, message: '填样衣名称', trigger: 'blur' }],
  brand: [{ required: true, message: '选品牌', trigger: 'change' }],
  categoryId: [{ required: true, message: '选品类', trigger: 'change' }],
  year: [{ required: true, message: '选年份', trigger: 'change' }],
  season: [{ required: true, message: '选季节', trigger: 'change' }],
}

/** 修改时带上，保存后换成新的 */
let version: number | undefined

async function load() {
  const options = Promise.all([categoryApi.enabledTree(), sizeGroupApi.options()]).then(([tree, groups]) => {
    categories.value = tree
    sizeGroups.value = groups
  })
  if (!editing) {
    await options
    await last.restore(form, {
      brand: dictHas('brand'), season: dictHas('season'), wave: dictHas('wave'),
      year: inList(() => [thisYear - 1, thisYear, thisYear + 1, thisYear + 2]),
      categoryId: inTree(() => categories.value, true),
      sizeGroupId: inList(() => sizeGroups.value.map((g) => g.id)),
    })
    guard.markSaved()
    return
  }
  try {
    const [d] = await Promise.all([sampleApi.get(id!), options])
    Object.assign(form, {
      name: d.name, brand: d.brand, categoryId: d.categoryId, year: d.year, season: d.season, wave: d.wave,
      designerId: d.designerId, patternMakerId: d.patternMakerId, source: d.source, sizeGroupId: d.sizeGroupId,
      sampleFactoryId: d.sampleFactoryId, sampleDate: d.sampleDate, remark: d.remark ?? '',
      colors: d.colors.map((c) => ({ colorId: c.colorId, code: c.code, baseName: c.baseName ?? c.name, hex: c.hex ?? null, name: c.customName ?? null })),
    })
    Object.assign(names, { code: d.code, designer: d.designerName, patternMaker: d.patternMakerName, factory: d.sampleFactoryName,
      category: d.categoryName, sizeGroup: d.sizeGroupName })
    version = d.version
    tabs.rename(path, `修改 ${d.code}`)
    loaded.value = true
    guard.markSaved()
  } catch (e) {
    if (e instanceof ApiError && e.code === 404) notFound.value = true
    else throw e
  }
}
onMounted(load)

function body(): SampleForm {
  return {
    name: form.name.trim(), brand: form.brand, categoryId: form.categoryId, year: form.year, season: form.season, wave: form.wave,
    designerId: form.designerId, patternMakerId: form.patternMakerId, source: form.source, sizeGroupId: form.sizeGroupId,
    sampleFactoryId: form.sampleFactoryId, sampleDate: form.sampleDate, remark: form.remark,
    colors: form.colors.map((c) => ({ colorId: c.colorId, name: c.name })),
    images: form.images, version,
  }
}

async function resetForNext() {
  version = undefined
  guard.discardUploads()
  Object.assign(form, {
    name: '', brand: '', categoryId: null, year: thisYear + 1, season: '', wave: null,
    designerId: user.info?.id ?? null, patternMakerId: null, source: 'OWN', sizeGroupId: null, sampleFactoryId: null,
    sampleDate: null, remark: '', colors: [], images: [],
  })
  Object.assign(names, {
    code: '', designer: (user.info?.nickname ?? null) as string | null, patternMaker: null,
    factory: null, category: null, sizeGroup: null,
  })
  await last.restore(form, {
    brand: dictHas('brand'), season: dictHas('season'), wave: dictHas('wave'),
    year: inList(() => [thisYear - 1, thisYear, thisYear + 1, thisYear + 2]),
    categoryId: inTree(() => categories.value, true),
    sizeGroupId: inList(() => sizeGroups.value.map((g) => g.id)),
  })
  formRef.value?.clearValidate()
  guard.markSaved()
}

function notifySaved(code: string, sampleId: string) {
  const msg = ElMessage.success({
    duration: 5000,
    message: h('span', [
      `已保存样衣 ${code}`,
      h(
        'a',
        {
          style: 'color: var(--lm-on-accent); text-decoration: underline; margin-left: 8px; cursor: pointer',
          onClick: () => {
            msg.close()
            void router.push(`/samples/${sampleId}`)
          },
        },
        '查看详情',
      ),
    ]),
  })
}

async function save(andNext = false) {
  if (!(await guard.waitForUploads())) return
  try {
    await formRef.value?.validate()
  } catch {
    ElMessage.warning('有几项没填对，看标红的地方')
    return
  }
  saving.value = true
  try {
    if (editing) {
      version = await sampleApi.update(id!, body())
      ElMessage.success(`${names.code} 已保存`)
      await leave(`/samples/${id}`)
    } else {
      const r = await sampleApi.create(body())
      last.save(form, [...REMEMBERED])
      if (andNext) {
        notifySaved(r.code, r.id)
        await resetForNext()
      } else {
        ElMessage.success(`样衣 ${r.code} 建好了`)
        await leave(`/samples/${r.id}`)
      }
    }
  } finally {
    saving.value = false
  }
}

function onSaveCommand(cmd: string) {
  if (cmd === 'next') void save(true)
}

/** 去别的页，关掉这个表单页签（取消是明确不要了，不再问） */
async function leave(to: string) {
  guard.discardUploads()
  guard.markSaved()
  await router.push(to)
  tabs.close(path, to)
}

const backTo = editing ? `/samples/${id}` : '/samples'
</script>

<template>
  <div>
    <PageHeader :title="editing ? `修改样衣 ${names.code}` : '新建样衣'" :back="{ label: editing ? names.code || '样衣' : '样衣', to: backTo }">
      <template #actions>
        <el-button @click="leave(backTo)">取消</el-button>
        <el-dropdown v-if="!editing" split-button type="primary" :disabled="!loaded || saving" @click="save(false)" @command="onSaveCommand">
          建好
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="next" :disabled="!loaded || saving">保存并新建下一个</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button v-else type="primary" :loading="saving" :disabled="!loaded" @click="save(false)">保存</el-button>
      </template>
    </PageHeader>

    <BlankState v-if="notFound" title="这个样衣不存在，可能已经删了">
      <el-button @click="leave('/samples')">回样衣列表</el-button>
    </BlankState>

    <div v-else class="page">
      <el-form ref="formRef" v-loading="!loaded" :model="form" :rules="rules" label-position="top" class="form-grid sample-form">
        <el-form-item label="名称" prop="name">
          <el-input v-model="form.name" maxlength="100" placeholder="如：双排扣羊毛风衣" />
        </el-form-item>
        <el-form-item label="品牌" prop="brand">
          <DictSelect v-model="form.brand" type="brand" no-data-text="品牌字典还没有选项：找管理员在字典管理里加" />
        </el-form-item>
        <el-form-item label="品类" prop="categoryId">
          <el-tree-select v-model="form.categoryId" :data="categoryOptions" filterable default-expand-all placeholder="选到最末一级" />
        </el-form-item>
        <el-form-item label="年份、季节" prop="season">
          <div class="pair">
            <el-select v-model="form.year" filterable style="width: 96px">
              <el-option v-for="y in years" :key="y" :label="String(y)" :value="y" />
            </el-select>
            <DictSelect v-model="form.season" type="season" />
          </div>
        </el-form-item>
        <el-form-item label="波段">
          <DictSelect v-model="form.wave" type="wave" clearable />
        </el-form-item>
        <el-form-item label="来源">
          <el-select v-model="form.source" filterable>
            <el-option v-for="o in sourceOptions" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="设计师">
          <UserSelect v-model="form.designerId" :label="names.designer" clearable />
        </el-form-item>
        <el-form-item label="版师">
          <UserSelect v-model="form.patternMakerId" :label="names.patternMaker" clearable />
        </el-form-item>
        <el-form-item label="打样工厂">
          <SupplierSelect v-model="form.sampleFactoryId" usage="SAMPLE" :label="names.factory" clearable placeholder="外面打的选工厂，自己版房打的空着" />
        </el-form-item>
        <el-form-item label="尺码组（选填，转款时还能改）">
          <el-select v-model="form.sizeGroupId" filterable clearable placeholder="还没定就空着">
            <el-option v-for="g in sizeGroupOptions" :key="g.id" :label="g.label" :value="g.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="颜色（选填）" class="full">
          <SampleColors v-model="form.colors" />
        </el-form-item>
        <el-form-item v-if="!editing" label="图片（第一张是主图）" class="full">
          <ImageUpload v-model="form.images" />
        </el-form-item>
        <el-form-item label="备注" class="full">
          <el-input v-model="form.remark" type="textarea" :rows="2" maxlength="500" />
        </el-form-item>
      </el-form>
    </div>
  </div>
</template>

<style scoped>
.sample-form {
  max-width: 880px;
}

.pair {
  display: flex;
  gap: 8px;
  width: 100%;
}
</style>
