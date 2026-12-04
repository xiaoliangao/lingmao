<script setup lang="ts">
import { techPackApi } from '@/api/techpack'
import DictSelect from '@/components/DictSelect.vue'
import { reloadDict, useDict } from '@/composables/useDict'

/**
 * 物料清单的部位下拉（RFC 023 §17）：字典 bom_part 的选项，也能直接输入一个没有的名字回车，
 * 马上加进字典（POST /api/tech-packs/bom-parts，同名已有返回已有的），这一格换成新加的值。
 * 只在能改物料清单的地方用（权限后端再管一道）。size、placeholder、class 落到里面的下拉上。
 *
 *   <BomPartSelect v-model="row.part" size="small" placeholder="选部位" />
 */
const model = defineModel<string>({ required: true })
const parts = useDict('bom_part')

async function onChange(value: string | undefined) {
  const text = (value ?? '').trim()
  if (!text || parts.options.value.some((o) => o.value === text)) return
  // 同名的有启用的用启用的；只有停用的也用它（不自动启用，显示"已停用"，和后端 bom-parts 一样）
  const same = parts.options.value.find((o) => o.label === text && o.status === 1) ?? parts.options.value.find((o) => o.label === text)
  if (same) {
    model.value = same.value
    return
  }
  try {
    const option = await techPackApi.addBomPart(text)
    await reloadDict('bom_part')
    model.value = option.value
  } catch {
    model.value = ''
  }
}
</script>

<template>
  <DictSelect :model-value="model" type="bom_part" allow-create default-first-option
    @update:model-value="(v) => (model = typeof v === 'string' ? v : '')" @change="onChange" />
</template>
