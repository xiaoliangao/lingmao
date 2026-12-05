<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { bomPartApi } from '@/api/basic'
import type { BomPart } from '@/types/basic'
import FilterBar from '@/components/FilterBar.vue'
import StatusTag from '@/components/StatusTag.vue'
import { reloadDict } from '@/composables/useDict'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { formatDate } from '@/utils/format'
import { STATUS_OPTIONS, toggleStatus, type StatusFilter } from '../common'

/**
 * 基础 › 部位（RFC 024 §7）：物料清单的部位（字典 bom_part）。物料清单里输入新部位也加到这里。
 * 能新增、改名（连同排序）、启用、停用（内置的不能停用）；没有删除：BOM 行存的是部位的值，停用了下拉里不出，老的行照旧显示。
 * 部位不多（几十个），一次取全、页面上筛，不分页
 */
const all = ref<BomPart[]>([])
const loading = ref(false)
const keyword = ref('')
const status = ref<StatusFilter>('')

async function load() {
  loading.value = true
  try {
    all.value = await bomPartApi.list()
  } finally {
    loading.value = false
  }
}
onMounted(load)

const list = computed(() => {
  const text = keyword.value.trim().toLowerCase()
  return all.value.filter((p) => (status.value === '' || p.status === status.value) && (!text || p.label.toLowerCase().includes(text)))
})
const filtered = () => !!(keyword.value.trim() || status.value !== '')

/** 来源：内置或没有添加人的写"系统"，否则写添加人昵称、悬停看添加日期（RFC 028 #11） */
function sourceName(row: BomPart): string | null {
  if (row.builtin) return null
  return row.createByName?.trim() || null
}

function sourceTip(row: BomPart): string {
  const name = sourceName(row)
  if (!name) return ''
  const date = formatDate(row.createTime)
  return date ? `${name} · ${date} 添加` : ''
}

/** 改完部位，各处的部位下拉重新取 */
async function changed() {
  await Promise.all([load(), reloadDict('bom_part')])
}

// ---------- 新增、改名 ----------
const visible = ref(false)
const editing = ref<BomPart | null>(null)
const formRef = ref<FormInstance>()
const form = reactive({ label: '', sort: null as number | null })
const guard = useUnsavedChanges(form, visible)
const rules: FormRules = {
  label: [{ required: true, message: '请输入部位名称', trigger: 'blur' }],
}

function openCreate() {
  editing.value = null
  Object.assign(form, { label: '', sort: null })
  visible.value = true
}

function openEdit(row: BomPart) {
  editing.value = row
  Object.assign(form, { label: row.label, sort: row.sort })
  visible.value = true
}

async function save() {
  await formRef.value?.validate()
  const label = form.label.trim()
  if (editing.value) {
    await bomPartApi.update(editing.value.value, { label, sort: form.sort ?? editing.value.sort })
    ElMessage.success('已保存')
  } else {
    await bomPartApi.create({ label, sort: form.sort })
    ElMessage.success(`加了部位 ${label}`)
  }
  visible.value = false
  await changed()
}

async function toggle(row: BomPart) {
  if (await toggleStatus(row, `部位 ${row.label}`, bomPartApi, row.value, '停用后物料清单的部位下拉里选不到它，已经用了它的行照旧显示。')) await changed()
}
</script>

<template>
  <FilterBar v-model:keyword="keyword" placeholder="部位名称">
    <template #left>
      <el-segmented v-model="status" :options="STATUS_OPTIONS" />
    </template>
    <template #right>
      <el-button v-perm="'basic:basics:add'" type="primary" icon="Plus" @click="openCreate">新增部位</el-button>
    </template>
  </FilterBar>

  <el-table v-loading="loading" :data="list" :empty-text="filtered() ? '没有符合条件的部位' : '还没有部位，新增一个，或者在物料清单的部位下拉里直接输入'">
    <el-table-column prop="label" label="部位" min-width="160" />
    <el-table-column prop="sort" label="排序" width="90" class-name="num" />
    <el-table-column label="来源" width="120" :show-overflow-tooltip="false">
      <template #default="{ row }">
        <el-tooltip v-if="sourceTip(row as BomPart)" :content="sourceTip(row as BomPart)" placement="top" :show-after="200">
          <span class="source-name">{{ sourceName(row as BomPart) }}</span>
        </el-tooltip>
        <span v-else-if="sourceName(row as BomPart)" class="source-name" :title="sourceName(row as BomPart) ?? undefined">{{ sourceName(row as BomPart) }}</span>
        <span v-else class="dim">系统</span>
      </template>
    </el-table-column>
    <el-table-column label="状态" width="90">
      <template #default="{ row }">
        <StatusTag :tone="row.status === 1 ? 'active' : 'off'">{{ row.status === 1 ? '启用' : '停用' }}</StatusTag>
      </template>
    </el-table-column>
    <el-table-column label="操作" width="140" align="right">
      <template #default="{ row }">
        <el-button v-perm="'basic:basics:edit'" link @click="openEdit(row as BomPart)">编辑</el-button>
        <el-button v-if="!(row.builtin && row.status === 1)" v-perm="'basic:basics:edit'" link @click="toggle(row as BomPart)">{{ row.status === 1 ? '停用' : '启用' }}</el-button>
      </template>
    </el-table-column>
  </el-table>

  <el-dialog v-model="visible" :title="editing ? `编辑部位 ${editing.label}` : '新增部位'" width="min(420px, 94vw)" :before-close="guard.beforeClose">
    <el-form ref="formRef" class="form-grid" :model="form" :rules="rules" label-position="top">
      <el-form-item label="部位名称" prop="label">
        <el-input v-model="form.label" maxlength="64" placeholder="如 前片、袖口罗纹" />
      </el-form-item>
      <el-form-item label="排序">
        <el-input-number v-model="form.sort" :min="0" :max="9999" :controls="false" :placeholder="editing ? '' : '不填排最后'" />
      </el-form-item>
    </el-form>
    <p v-if="editing" class="hint">改名以后，已经用了这个部位的物料清单都显示新名字。</p>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" @click="save">{{ editing ? '保存' : '新增部位' }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.hint {
  margin: 0;
  font-size: 12px;
  color: var(--lm-muted);
}

.source-name {
  display: inline-block;
  max-width: 100%;
  overflow: hidden;
  line-height: inherit;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: middle;
}
</style>
