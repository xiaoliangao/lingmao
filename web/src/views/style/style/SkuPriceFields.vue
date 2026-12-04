<script setup lang="ts">
import { computed } from 'vue'
import { SKU_PRICES, type SkuPrices } from '@/types/style'
import { useFieldAccess } from '@/composables/useFieldAccess'

/**
 * SKU 上 7 种价格的输入（RFC 023 §14），一格一种，排成网格。成本价只给有"看成本"的人。
 * 新建款式的"价格"块、改一个 SKU、批量设价都用它；批量设价时空着 = 不改（placeholder 写"不改"）。
 *
 *   <SkuPriceFields v-model="form.prices" />
 *   <SkuPriceFields v-model="batch" blank-text="不改" />
 */
const props = withDefaults(defineProps<{ blankText?: string }>(), { blankText: '选填' })
const model = defineModel<SkuPrices>({ required: true })
const { canSeeCost } = useFieldAccess()
const fields = computed(() => SKU_PRICES.filter((f) => !f.cost || canSeeCost.value))
</script>

<template>
  <div class="sku-prices">
    <label v-for="f in fields" :key="f.key" class="field">
      <span class="label">{{ f.label }}（元）</span>
      <el-input-number
        v-model="model[f.key]"
        :min="0"
        :precision="2"
        :controls="false"
        :value-on-clear="null"
        :placeholder="props.blankText"
      />
    </label>
  </div>
</template>

<style scoped>
.sku-prices {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 12px 16px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.label {
  font-size: 13px;
  color: var(--lm-ink);
}

.field :deep(.el-input-number) {
  width: 100%;
}

.field :deep(.el-input-number .el-input__inner) {
  text-align: left;
}
</style>
