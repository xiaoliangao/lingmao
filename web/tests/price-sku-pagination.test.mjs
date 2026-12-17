import assert from 'node:assert/strict'
import test from 'node:test'
import {
  SKU_MAX_PAGES,
  SKU_PAGE_SIZE,
  fetchAllMaterialSkus,
  filterSkuOptions,
} from '../src/components/price/priceSku.ts'

function makeSkus(materialId, count) {
  return Array.from({ length: count }, (_, i) => ({
    skuId: `${materialId}-sku-${i + 1}`,
    materialId,
    label: `颜色${Math.floor(i / 21) + 1} · 规格${(i % 21) + 1}`,
    code: `MAT-${materialId}-S${String(i + 1).padStart(4, '0')}`,
  }))
}

for (const [count, expectedCalls] of [[0, 1], [499, 1], [500, 1], [501, 2], [525, 2]]) {
  test(`fetchAllMaterialSkus：${count} 个 SKU 共请求 ${expectedCalls} 次并取全至末项`, async () => {
    const all = makeSkus('m1', count)
    const calls = []
    const loaded = await fetchAllMaterialSkus(
      'm1',
      async (params) => {
        calls.push(params)
        const start = (params.page - 1) * params.size
        return { list: all.slice(start, start + params.size), total: all.length }
      },
      () => true,
    )
    assert.equal(calls.length, expectedCalls)
    assert.ok(calls.every((c) => c.materialId === 'm1' && c.size === SKU_PAGE_SIZE && !('keyword' in c)))
    assert.equal(loaded.length, count)
    if (count > 0) {
      assert.equal(loaded[0].skuId, 'm1-sku-1')
      assert.equal(loaded[count - 1].skuId, `m1-sku-${count}`)
    }
  })
}

test('fetchAllMaterialSkus：过滤非目标物料并对跨页重复 skuId 去重', async () => {
  const loaded = await fetchAllMaterialSkus(
    'm1',
    async ({ page }) => {
      if (page === 1) {
        return {
          total: 501,
          list: [
            ...Array.from({ length: 499 }, (_, i) => ({ skuId: `s-${i + 1}`, materialId: 'm1' })),
            { skuId: 'other-1', materialId: 'm2' },
          ],
        }
      }
      return {
        total: 501,
        list: [
          { skuId: 's-499', materialId: 'm1' },
          { skuId: 's-500', materialId: 'm1' },
        ],
      }
    },
    () => true,
  )
  assert.equal(loaded.length, 500)
  assert.equal(loaded[0].skuId, 's-1')
  assert.equal(loaded[499].skuId, 's-500')
})

test('fetchAllMaterialSkus：最多请求 SKU_MAX_PAGES 页防止死循环', async () => {
  let calls = 0
  const loaded = await fetchAllMaterialSkus(
    'm1',
    async ({ page }) => {
      calls += 1
      return {
        total: SKU_PAGE_SIZE * 50,
        list: Array.from({ length: SKU_PAGE_SIZE }, (_, i) => ({
          skuId: `p${page}-${i}`,
          materialId: 'm1',
        })),
      }
    },
    () => true,
  )
  assert.equal(calls, SKU_MAX_PAGES)
  assert.equal(loaded.length, SKU_PAGE_SIZE * SKU_MAX_PAGES)
})

test('fetchAllMaterialSkus：翻页途中 isCurrent 变为 false 时立即中止并返回 null', async () => {
  let current = true
  let calls = 0
  const loaded = await fetchAllMaterialSkus(
    'm1',
    async ({ page }) => {
      calls += 1
      if (page === 1) current = false
      return {
        total: 1000,
        list: Array.from({ length: SKU_PAGE_SIZE }, (_, i) => ({ skuId: `p${page}-${i}`, materialId: 'm1' })),
      }
    },
    () => current,
  )
  assert.equal(calls, 1)
  assert.equal(loaded, null)
})

test('filterSkuOptions：525 个 SKU 中可按颜色、规格、编码及多词定位末项', () => {
  const options = makeSkus('m1', 525)
  assert.equal(filterSkuOptions(options, '').length, 525)
  const byCode = filterSkuOptions(options, 's0525')
  assert.deepEqual(byCode.map((o) => o.skuId), ['m1-sku-525'])
  const byWords = filterSkuOptions(options, '颜色25 规格21')
  assert.deepEqual(byWords.map((o) => o.skuId), ['m1-sku-525'])
  assert.equal(filterSkuOptions(options, '不存在').length, 0)
})
