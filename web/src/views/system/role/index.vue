<script setup lang="ts">
import { useLatestRequest } from '@/composables/useLatestRequest'
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox, type ElTree, type FormInstance, type FormRules } from 'element-plus'
import { menuApi, roleApi } from '@/api/system'
import type { DataScope, MenuNode, Role } from '@/types/system'
import PageHeader from '@/components/PageHeader.vue'
import FilterBar from '@/components/FilterBar.vue'
import FilterItem from '@/components/FilterItem.vue'
import StatusTag from '@/components/StatusTag.vue'
import { useUnsavedChanges } from '@/composables/useUnsavedChanges'
import { allLeafIds, leafIds, matchesMenuNode, resolveCopiedMenuLeafKeys, withViewLeaf } from './roleMenuTree'

const ADMIN_CODE = 'admin'
const DATA_SCOPE_LABEL: Record<DataScope, string> = { ALL: '全部', SELF: '本人' }

// ---------- 列表 ----------
const query = reactive({ page: 1, size: 20, code: '', name: '' })
const list = ref<Role[]>([])
const total = ref(0)
const loading = ref(false)

const loadRequest = useLatestRequest()
async function load() {
  const read = loadRequest.begin()
  loading.value = true
  try {
    const result = await read.run(() => roleApi.page({ ...query, code: query.code.trim() || undefined, name: query.name.trim() || undefined }))
    if (!read.current()) return
    list.value = result.list
    total.value = result.total
  } catch (error) {
    if (read.current()) throw error
  } finally {
    if (read.current()) loading.value = false
  }
}

function search() {
  query.page = 1
  load()
}

onMounted(load)

// ---------- 新增 / 修改 ----------
const dialogVisible = ref(false)
const editingId = ref<string | null>(null)
const formRef = ref<FormInstance>()
const form = reactive({ code: '', name: '', sort: 0, status: 1, dataScope: 'SELF' as DataScope, auditAnyScope: false, allBusiness: false, remark: '' })
const guard = useUnsavedChanges(form, dialogVisible)
const rules: FormRules = {
  code: [
    { required: true, message: '请输入编码', trigger: 'blur' },
    { pattern: /^[a-z][a-z0-9_]*$/, message: '小写字母、数字、下划线，以字母开头', trigger: 'blur' },
  ],
  name: [{ required: true, message: '请输入名称', trigger: 'blur' }],
}

function openCreate() {
  editingId.value = null
  // 默认"本人"：忘了改最多是看不到别人的单，不会看到不该看的（RFC 001 §8）
  Object.assign(form, { code: '', name: '', sort: 0, status: 1, dataScope: 'SELF', auditAnyScope: false, allBusiness: false, remark: '' })
  dialogVisible.value = true
}

function openEdit(row: Role) {
  editingId.value = row.id
  Object.assign(form, {
    code: row.code, name: row.name, sort: row.sort, status: row.status, dataScope: row.dataScope, auditAnyScope: row.auditAnyScope,
    allBusiness: row.allBusiness ?? false,
    remark: row.remark ?? '',
  })
  dialogVisible.value = true
}

async function save() {
  await formRef.value?.validate()
  // 全部范围用不着"审核不受数据范围限制"，后端也存 false
  const data = { ...form, auditAnyScope: form.dataScope === 'SELF' && form.auditAnyScope, remark: form.remark || null }
  if (editingId.value === null) {
    await roleApi.create(data)
  } else {
    await roleApi.update(editingId.value, data)
  }
  ElMessage.success('已保存')
  dialogVisible.value = false
  load()
}

async function remove(row: Role) {
  await ElMessageBox.confirm(`删除以后"${row.name}"这个角色就没了。已经分给用户的删不掉，要先把它从用户身上去掉。`, '删除角色', {
    confirmButtonText: '删除',
    cancelButtonText: '取消',
    confirmButtonClass: 'el-button--danger',
  })
  await roleApi.remove(row.id)
  ElMessage.success('已删除')
  load()
}

// ---------- 分配菜单 ----------
const menuDialogVisible = ref(false)
const menuRole = ref<Role | null>(null)
const menuTree = ref<MenuNode[]>([])
const treeRef = ref<InstanceType<typeof ElTree>>()
const menuKeyword = ref('')
const copyRoleOptions = ref<Role[]>([])
const copyFromRoleId = ref('')
const copyingRole = ref(false)
const menuCheckedKeys = ref<string[]>([])
const menuReady = ref(false)
const menuGuard = useUnsavedChanges(menuCheckedKeys, menuDialogVisible, {
  identity: () => menuRole.value?.id ?? null,
  ready: () => menuReady.value,
  restore(value) {
    if (!Array.isArray(value)) return
    treeRef.value?.setCheckedKeys(value.map(String))
    syncMenuCheckedSnapshot()
  },
})
watch(
  menuDialogVisible,
  (open) => {
    if (!open) menuReady.value = false
  },
  { flush: 'sync' },
)

/** 全部业务权限的角色（RFC 024 §6）：分配权限的树灰掉、全勾上，分配照存但不起作用 */
const menuAll = computed(() => !!menuRole.value?.allBusiness)
const treeProps = { label: 'name', children: 'children', disabled: () => menuAll.value }
const copyableRoles = computed(() =>
  copyRoleOptions.value.filter((r) => r.code !== ADMIN_CODE && r.id !== menuRole.value?.id),
)

watch(menuKeyword, (val) => {
  treeRef.value?.filter(val.trim())
})

/** 搜到页面时它下面的按钮也留着（勾页面就是勾全部按钮，得看得见） */
function filterMenuNode(value: string, _data: unknown, node: { data: unknown; parent: unknown }): boolean {
  for (let n: { data: unknown; parent: unknown } | null = node; n && n.data && !Array.isArray(n.data); n = n.parent as typeof n) {
    if (matchesMenuNode(n.data as MenuNode, value)) return true
  }
  return false
}

function expandAllMenus(expanded: boolean) {
  const store = treeRef.value?.store as { nodesMap?: Record<string, { expanded: boolean }> } | undefined
  const nodesMap = store?.nodesMap
  if (!nodesMap) return
  for (const node of Object.values(nodesMap)) {
    node.expanded = expanded
  }
}

function syncMenuCheckedSnapshot() {
  menuCheckedKeys.value = [...((treeRef.value?.getCheckedKeys() ?? []) as string[])].sort()
}

async function copyFromRole(sourceId: string) {
  if (!sourceId) return
  const source = copyableRoles.value.find((r) => r.id === sourceId)
  if (!source) return
  copyingRole.value = true
  try {
    const ids = source.allBusiness ? [] : await roleApi.menuIds(source.id)
    const keys = resolveCopiedMenuLeafKeys(menuTree.value, source, ids)
    treeRef.value?.setCheckedKeys(keys)
    syncMenuCheckedSnapshot()
    ElMessage.success(`已勾选「${source.name}」的权限，核对后点「保存权限」`)
  } finally {
    copyingRole.value = false
    copyFromRoleId.value = ''
  }
}

async function openMenus(row: Role) {
  menuReady.value = false
  menuRole.value = row
  menuKeyword.value = ''
  copyFromRoleId.value = ''
  const [tree, ids, roles] = await Promise.all([menuApi.tree(), roleApi.menuIds(row.id), roleApi.options()])
  // 管理后台的菜单只给超级管理员，不能分给角色，这里不列出来
  menuTree.value = withViewLeaf(tree.filter((menu) => !menu.adminOnly))
  copyRoleOptions.value = roles
  menuDialogVisible.value = true
  await nextTick()
  treeRef.value?.setCheckedKeys(row.allBusiness ? allLeafIds(menuTree.value) : leafIds(menuTree.value, new Set(ids)))
  syncMenuCheckedSnapshot()
  menuGuard.markSaved()
  menuReady.value = true
}

async function saveMenus() {
  const tree = treeRef.value!
  // 全选的 + 半选的（部分下级被勾了的上级），上级也要存，侧边栏才显示得出目录。"查看"叶子换回页面自己的 id
  const keys = [...tree.getCheckedKeys(), ...tree.getHalfCheckedKeys()] as string[]
  const ids = [...new Set(keys.map((id) => String(id).replace(/^view:/, '')))]
  await roleApi.assignMenus(menuRole.value!.id, ids)
  ElMessage.success('权限已保存，用户刷新页面后生效')
  menuGuard.markSaved()
  menuDialogVisible.value = false
}
</script>

<template>
  <div>
    <PageHeader>
      <template #actions>
        <el-button v-perm="'system:role:add'" type="primary" icon="Plus" @click="openCreate">新增角色</el-button>
      </template>
    </PageHeader>

    <FilterBar v-model:keyword="query.name" placeholder="角色名称" @search="search">
      <FilterItem label="编码" :text="query.code.trim()" @clear="query.code = ''">
        <el-input v-model="query.code" clearable placeholder="输入一部分也行" />
      </FilterItem>
    </FilterBar>

    <el-table v-loading="loading" :data="list" :empty-text="query.name || query.code ? '没有符合条件的角色' : '暂无角色'">
      <el-table-column prop="name" label="名称" width="120" />
      <el-table-column prop="code" label="编码" width="140" class-name="code" />
      <el-table-column prop="sort" label="排序" width="80" align="right" class-name="num" />
      <el-table-column label="数据范围" width="150">
        <template #default="{ row }">
          {{ DATA_SCOPE_LABEL[(row as Role).dataScope] }}<span v-if="(row as Role).auditAnyScope" class="dim"> · 审核不限</span>
        </template>
      </el-table-column>
      <el-table-column label="功能权限" width="140">
        <template #default="{ row }">
          <template v-if="row.code === ADMIN_CODE">全部，含管理后台</template>
          <template v-else-if="(row as Role).allBusiness">全部业务</template>
          <span v-else class="dim">按分配</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <StatusTag :tone="row.status === 1 ? 'active' : 'off'">{{ row.status === 1 ? '启用' : '停用' }}</StatusTag>
        </template>
      </el-table-column>
      <el-table-column prop="remark" label="备注" min-width="160" show-overflow-tooltip />
      <el-table-column label="操作" width="240" align="right">
        <template #default="{ row }">
          <template v-if="row.code !== ADMIN_CODE">
            <el-button v-perm="'system:role:edit'" link @click="openEdit(row as Role)">编辑</el-button>
            <el-button v-perm="'system:role:edit'" link @click="openMenus(row as Role)">分配权限</el-button>
            <el-button v-perm="'system:role:remove'" link type="danger" @click="remove(row as Role)">删除</el-button>
          </template>
          <span v-else class="dim">拥有全部权限</span>
        </template>
      </el-table-column>
    </el-table>

    <el-pagination
      v-model:current-page="query.page"
      v-model:page-size="query.size"
      class="pagination"
      layout="total, sizes, prev, pager, next"
      :page-sizes="[20, 50, 100]"
      :total="total"
      @change="load"
    />

    <el-dialog
      v-model="dialogVisible"
      :title="editingId === null ? '新增角色' : '编辑角色'"
      width="min(520px, 94vw)"
      :before-close="guard.beforeClose"
    >
      <el-form ref="formRef" class="form-grid" :model="form" :rules="rules" label-position="top">
        <el-form-item label="名称" prop="name">
          <el-input v-model="form.name" placeholder="如 仓管" />
        </el-form-item>
        <el-form-item label="编码" prop="code">
          <el-input v-model="form.code" placeholder="如 warehouse_keeper" />
        </el-form-item>
        <el-form-item label="排序">
          <el-input-number v-model="form.sort" :min="0" />
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="form.status">
            <el-radio :value="1">启用</el-radio>
            <el-radio :value="0">停用</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="功能权限" class="full">
          <el-checkbox v-model="form.allBusiness">全部业务权限</el-checkbox>
          <p class="dim field-tip">勾上后业务上和超级管理员一样：所有业务菜单、按钮、看成本这些都有，以后新加的功能也有，数据范围、品类线都算全部，不用再分配。管理后台照旧只给超级管理员</p>
        </el-form-item>
        <el-form-item v-if="!form.allBusiness" label="数据范围" class="full">
          <el-radio-group v-model="form.dataScope">
            <el-radio value="ALL">全部</el-radio>
            <el-radio value="SELF">本人</el-radio>
          </el-radio-group>
          <p class="dim field-tip">本人：只看自己是制单人，或者商品专员、跟单员、采购员是自己的单据</p>
          <template v-if="form.dataScope === 'SELF'">
            <el-checkbox v-model="form.auditAnyScope">审核不受数据范围限制</el-checkbox>
            <p class="dim field-tip">勾上后，有审核权限的订单变更单、物料出入库单、盘点单，别人建的待审单也看得到、审得了</p>
          </template>
        </el-form-item>
        <el-form-item label="备注" class="full">
          <el-input v-model="form.remark" type="textarea" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" @click="save">{{ editingId === null ? '新增角色' : '保存' }}</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="menuDialogVisible"
      :title="`${menuRole?.name ?? ''}能用的功能`"
      width="min(520px, 94vw)"
      :before-close="menuGuard.beforeClose"
    >
      <p v-if="menuAll" class="dialog-tip pending">这个角色开着「全部业务权限」，所有业务功能都有，下面的勾选不起作用。要按功能分配，先在「编辑」里把它关掉</p>
      <p v-else class="dim dialog-tip">勾选业务菜单里的页面和按钮；管理后台只给超级管理员</p>
      <div v-if="menuTree.length" class="tree-toolbar">
        <el-input
          v-model="menuKeyword"
          size="small"
          clearable
          prefix-icon="Search"
          placeholder="搜索菜单、按钮或权限"
          class="tree-search"
        />
        <button type="button" class="hdr-btn" @click="expandAllMenus(true)">全部展开</button>
        <button type="button" class="hdr-btn" @click="expandAllMenus(false)">全部收起</button>
        <el-select
          v-if="!menuAll && copyableRoles.length"
          v-model="copyFromRoleId"
          size="small"
          filterable
          clearable
          :loading="copyingRole"
          placeholder="从别的角色复制"
          class="copy-select"
          @change="copyFromRole"
        >
          <el-option v-for="r in copyableRoles" :key="r.id" :label="r.name" :value="r.id" />
        </el-select>
      </div>
      <div v-if="menuTree.length" class="tree-scroll">
        <el-tree
          ref="treeRef"
          :data="menuTree"
          node-key="id"
          show-checkbox
          default-expand-all
          :props="treeProps"
          :filter-node-method="filterMenuNode"
          @check="syncMenuCheckedSnapshot"
        />
      </div>
      <p v-else class="dim">暂无业务菜单</p>
      <template #footer>
        <el-button @click="menuDialogVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!menuTree.length || menuAll" @click="saveMenus">保存权限</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.dialog-tip {
  margin-bottom: 12px;
  font-size: 12.5px;
}

.dialog-tip.pending {
  color: var(--lm-pending-text);
}

.field-tip {
  width: 100%;
  margin-top: 2px;
  font-size: 12.5px;
  line-height: 1.5;
}

.tree-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.tree-search {
  flex: 1;
  min-width: 160px;
}

.copy-select {
  width: 160px;
}

.tree-scroll {
  max-height: 55vh;
  overflow-y: auto;
  padding-right: 4px;
}
</style>
