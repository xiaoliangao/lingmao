<script setup lang="ts">
import { computed, reactive, ref, shallowRef } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { categoryApi, sizeGroupApi } from '@/api/basic'
import { sampleApi } from '@/api/sample'
import ColorSelect from '@/components/ColorSelect.vue'
import DictSelect from '@/components/DictSelect.vue'
import ImageUpload from '@/components/ImageUpload.vue'
import SupplierSelect from '@/components/SupplierSelect.vue'
import UserSelect from '@/components/UserSelect.vue'
import { useDict } from '@/composables/useDict'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { useUserStore } from '@/stores/user'
import type { SizeGroup, TreeNode } from '@/types/basic'
import type { SampleDetail, SampleForm } from '@/types/sample'
import { businessToday } from '@/utils/businessDate'

/**
 * 新建、修改样衣（RFC 021 §2）。研发阶段只记基础信息：尺码组、颜色选填，转成款式时在"新建款式"表单上还能改。
 * 新建时能带图片；修改时图片在详情页换。
 *
 *   <SampleFormDialog ref="formRef" @saved="(id) => router.push(`/samples/${id}`)" />
 *   formRef.value.open()          新建
 *   formRef.value.open(detail)    修改
 */
const emit = defineEmits<{ saved: [id: string] }>()
const user = useUserStore()
const sources = useDict('style_source')

const visible = ref(false)
const editing = ref<SampleDetail | null>(null)
const saving = ref(false)
const formRef = ref<FormInstance>()
const thisYear = Number(businessToday().slice(0, 4))

const empty = (): SampleForm => ({
  name: '', brand: '', categoryId: null, year: thisYear + 1, season: '', wave: null,
  designerId: user.info?.id ?? null, patternMakerId: null, source: 'OWN', sizeGroupId: null, sampleFactoryId: null,
  fabricDesc: '', sampleDate: businessToday(), remark: '', colorIds: [], images: [],
})
const form = reactive<SampleForm>(empty())
const guard = useUnsavedChanges(form, visible)
/** 修改时给下拉显示名字 */
const names = reactive({ designer: null as string | null, patternMaker: null as string | null, factory: null as string | null,
  category: null as string | null, sizeGroup: null as string | null })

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
  const list = sizeGroups.value.map((g) => ({ id: g.id, label: `${g.name}　${g.sizes.join(' ')}` }))
  if (form.sizeGroupId && names.sizeGroup && !list.some((g) => g.id === form.sizeGroupId)) {
    list.unshift({ id: form.sizeGroupId, label: `${names.sizeGroup}（已停用）` })
  }
  return list
})
/** 样衣不收"客户来样"（TRADE 收起来了） */
const sourceOptions = computed(() => sources.enabled.value.filter((o) => o.value !== 'CUSTOMER_SAMPLE'))
const years = computed(() => [...new Set([thisYear - 1, thisYear, thisYear + 1, thisYear + 2, form.year].filter((y): y is number => !!y))].sort())

const rules: FormRules = {
  name: [{ required: true, message: '填样衣名称', trigger: 'blur' }],
  brand: [{ required: true, message: '选品牌', trigger: 'change' }],
  categoryId: [{ required: true, message: '选品类', trigger: 'change' }],
  year: [{ required: true, message: '选年份', trigger: 'change' }],
  season: [{ required: true, message: '选季节', trigger: 'change' }],
}

async function open(d?: SampleDetail) {
  const [tree, groups] = await Promise.all([categoryApi.enabledTree(), sizeGroupApi.options()])
  categories.value = tree
  sizeGroups.value = groups
  editing.value = d ?? null
  if (d) {
    Object.assign(form, {
      name: d.name, brand: d.brand, categoryId: d.categoryId, year: d.year, season: d.season, wave: d.wave,
      designerId: d.designerId, patternMakerId: d.patternMakerId, source: d.source, sizeGroupId: d.sizeGroupId,
      sampleFactoryId: d.sampleFactoryId, fabricDesc: d.fabricDesc ?? '', sampleDate: d.sampleDate, remark: d.remark ?? '',
      colorIds: d.colors.map((c) => c.colorId), images: [], version: d.version,
    })
    Object.assign(names, { designer: d.designerName, patternMaker: d.patternMakerName, factory: d.sampleFactoryName,
      category: d.categoryName, sizeGroup: d.sizeGroupName })
  } else {
    Object.assign(form, empty())
    Object.assign(names, { designer: user.info?.nickname ?? null, patternMaker: null, factory: null, category: null, sizeGroup: null })
  }
  visible.value = true
  formRef.value?.clearValidate()
}

async function save() {
  if (!(await guard.waitForUploads())) return
  try {
    await formRef.value?.validate()
  } catch {
    ElMessage.warning('有几项没填对，看标红的地方')
    return
  }
  saving.value = true
  try {
    if (editing.value) {
      await sampleApi.update(editing.value.id, form)
      ElMessage.success(`${editing.value.code} 已保存`)
      visible.value = false
      emit('saved', editing.value.id)
    } else {
      const r = await sampleApi.create(form)
      ElMessage.success(`样衣 ${r.code} 建好了`)
      visible.value = false
      emit('saved', r.id)
    }
  } finally {
    saving.value = false
  }
}

defineExpose({ open })
</script>

<template>
  <el-dialog v-model="visible" :title="editing ? `修改样衣 ${editing.code}` : '新建样衣'" width="min(720px, 96vw)" :before-close="guard.beforeClose">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" class="form-grid">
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
      <el-form-item label="打样日期">
        <el-date-picker v-model="form.sampleDate" value-format="YYYY-MM-DD" clearable />
      </el-form-item>
      <el-form-item label="面料说明" class="full">
        <el-input v-model="form.fabricDesc" maxlength="255" placeholder="还没建物料档案的面料也能写，如：天丝混纺 280g，XX 面料行" />
      </el-form-item>
      <el-form-item label="尺码组（选填，转款时还能改）">
        <el-select v-model="form.sizeGroupId" filterable clearable placeholder="还没定就空着">
          <el-option v-for="g in sizeGroupOptions" :key="g.id" :label="g.label" :value="g.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="颜色（选填）" class="full">
        <ColorSelect v-model="form.colorIds" />
      </el-form-item>
      <el-form-item v-if="!editing" label="图片（第一张是主图）" class="full">
        <ImageUpload v-model="form.images" />
      </el-form-item>
      <el-form-item label="备注" class="full">
        <el-input v-model="form.remark" type="textarea" :rows="2" maxlength="500" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">{{ editing ? '保存' : '建好' }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.pair {
  display: flex;
  gap: 8px;
  width: 100%;
}
</style>
