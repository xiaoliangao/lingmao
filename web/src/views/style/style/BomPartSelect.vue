<script setup lang="ts">
import { computed, ref } from 'vue'
import { techPackApi } from '@/api/techpack'
import { reloadDict, useDict } from '@/composables/useDict'

/**
 * 物料清单的部位下拉（RFC 023 §17、RFC 024 §7）：字典 bom_part 的选项，能搜；输入一个没有的名字，下拉最后一项是
 * "＋ 新增部位「…」"，点它或（没有别的匹配时）按回车就加进字典（POST /api/tech-packs/bom-parts，同名已有返回已有的），
 * 这一格换成新加的值。没点就离开，输入的字照旧清掉，不偷偷建。部位在 资料 › 基础 › 部位 里维护。
 * 只在能改物料清单的地方用（权限后端再管一道）。size、placeholder、class、clearable 落到里面的下拉上。
 *
 *   <BomPartSelect v-model="row.part" size="small" />
 */
const model = defineModel<string>({ required: true })
const parts = useDict('bom_part')

/** "新增"那一项的值：带一个不会出现在字典值里的前缀，选中时认出来 */
const CREATE = '\u0000create:'
const query = ref('')
const creating = ref(false)

const shown = computed(() => {
  const text = query.value.trim().toLowerCase()
  return parts.options.value
    // 停用的不列；已经选中的、或者名字正好是输入的（同名的就用它，不新建）照样列出来，标"已停用"
    .filter((o) => o.status === 1 || o.value === model.value || (text && o.label.toLowerCase() === text))
    .filter((o) => !text || o.label.toLowerCase().includes(text))
    .map((o) => ({ value: o.value, label: o.status === 1 ? o.label : `${o.label}（已停用）` }))
})

/** 输入的名字没有一模一样的，就出"新增"这一项 */
const createText = computed(() => {
  const text = query.value.trim()
  if (!text || text.length > 64) return ''
  return parts.options.value.some((o) => o.label === text) ? '' : text
})

function onFilter(text: string) {
  query.value = text
}

function onVisible(open: boolean) {
  if (!open) query.value = ''
}

async function onPick(value: string | undefined) {
  if (value == null || !value.startsWith(CREATE)) {
    model.value = value ?? ''
    return
  }
  const text = value.slice(CREATE.length)
  creating.value = true
  try {
    const option = await techPackApi.addBomPart(text)
    await reloadDict('bom_part')
    model.value = option.value
  } finally {
    creating.value = false
  }
}
</script>

<template>
  <el-select
    :model-value="model || undefined"
    filterable
    default-first-option
    :filter-method="onFilter"
    :loading="parts.loading.value || creating"
    placeholder="选部位或输入新的"
    no-match-text="没有匹配的部位"
    no-data-text="还没有部位，输入名字新增"
    @update:model-value="onPick"
    @visible-change="onVisible"
  >
    <el-option v-for="o in shown" :key="o.value" :label="o.label" :value="o.value" />
    <el-option v-if="createText" :key="CREATE" :label="createText" :value="CREATE + createText" class="create-option">
      ＋ 新增部位「{{ createText }}」
    </el-option>
  </el-select>
</template>

<style scoped>
.create-option {
  color: var(--lm-accent);
}
</style>
