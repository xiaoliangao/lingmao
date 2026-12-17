import assert from 'node:assert/strict'
import test from 'node:test'
import { computed, effectScope, nextTick, ref } from 'vue'
import { clampPage, sliceLocalPage, useLocalPagination } from '../src/composables/useLocalPagination.ts'

function makeSkus(count) {
  return Array.from({ length: count }, (_, i) => ({
    id: String(i + 1),
    code: `SKU-${String(i + 1).padStart(5, '0')}`,
    status: i % 2 === 0 ? 1 : 0,
  }))
}

function mountPagination(initialCount) {
  const all = ref(makeSkus(initialCount))
  const keyword = ref('')
  const status = ref('')
  const filtered = computed(() => {
    const kw = keyword.value.trim().toUpperCase()
    return all.value.filter(
      (s) => (status.value === '' || s.status === status.value) && (!kw || s.code.includes(kw)),
    )
  })
  const scope = effectScope()
  const pager = scope.run(() =>
    useLocalPagination(filtered, {
      pageSizes: [200, 500],
      resetOn: [keyword, status],
    }),
  )
  return { all, keyword, status, filtered, pager, stop: () => scope.stop() }
}

test('sliceLocalPage / clampPage：0、200、201、20,000 条切片与异常页码夹紧', () => {
  assert.deepEqual(clampPage(0, 0, 200), { page: 1, size: 200, totalPages: 1 })
  assert.deepEqual(clampPage(-3, 500, 200), { page: 1, size: 200, totalPages: 3 })
  assert.deepEqual(clampPage(Number.NaN, 500, 200), { page: 1, size: 200, totalPages: 3 })
  assert.deepEqual(clampPage(99, 201, 200), { page: 2, size: 200, totalPages: 2 })
  assert.deepEqual(clampPage(2, 10, 0), { page: 2, size: 1, totalPages: 10 })

  const empty = sliceLocalPage([], 1, 200)
  assert.equal(empty.items.length, 0)
  assert.equal(empty.totalPages, 1)

  const exact = sliceLocalPage(makeSkus(200), 1, 200)
  assert.equal(exact.items.length, 200)
  assert.equal(exact.items[0].id, '1')
  assert.equal(exact.items[199].id, '200')
  assert.equal(exact.totalPages, 1)

  const over = sliceLocalPage(makeSkus(201), 2, 200)
  assert.equal(over.totalPages, 2)
  assert.deepEqual(over.items.map((s) => s.id), ['201'])

  const large = sliceLocalPage(makeSkus(20_000), 100, 200)
  assert.equal(large.totalPages, 100)
  assert.equal(large.items.length, 200)
  assert.equal(large.items[0].id, '19801')
  assert.equal(large.items[199].id, '20000')
})

test('useLocalPagination：0、200、201、20,000 条的分页显示阈值与每页条数切换', async () => {
  const { all, pager, stop } = mountPagination(0)
  assert.equal(pager.size.value, 200)
  assert.deepEqual(pager.pageSizes, [200, 500])
  assert.equal(pager.showPagination.value, false)
  assert.equal(pager.items.value.length, 0)

  all.value = makeSkus(200)
  await nextTick()
  assert.equal(pager.showPagination.value, false)
  assert.equal(pager.items.value.length, 200)

  all.value = makeSkus(201)
  await nextTick()
  assert.equal(pager.showPagination.value, true)
  assert.equal(pager.totalPages.value, 2)
  assert.equal(pager.items.value.length, 200)
  pager.page.value = 2
  assert.deepEqual(pager.items.value.map((s) => s.id), ['201'])

  // 20,000 条在第 100 页切到每页 500 条时自动退到第 40 页
  all.value = makeSkus(20_000)
  await nextTick()
  pager.page.value = 100
  assert.equal(pager.items.value[0].id, '19801')
  pager.size.value = 500
  await nextTick()
  assert.equal(pager.totalPages.value, 40)
  assert.equal(pager.page.value, 40)
  assert.equal(pager.items.value.length, 500)
  assert.equal(pager.items.value[499].id, '20000')

  // 300 条即使切到每页 500 条也保留分页（超过 200 阈值，方便切回 200）
  all.value = makeSkus(300)
  await nextTick()
  assert.equal(pager.showPagination.value, true)
  assert.equal(pager.page.value, 1)

  stop()
})

test('useLocalPagination：换关键字、换启用/停用分段及清空筛选后回到第 1 页', async () => {
  const { keyword, status, pager, stop } = mountPagination(20_000)
  pager.page.value = 15
  await nextTick()

  // 换关键字（结果仍有多页）回到第 1 页
  keyword.value = 'SKU-0'
  await nextTick()
  assert.equal(pager.page.value, 1)
  assert.ok(pager.totalPages.value > 1)

  // 翻页后换状态分段回到第 1 页
  pager.page.value = 5
  await nextTick()
  status.value = 1
  await nextTick()
  assert.equal(pager.page.value, 1)

  // 翻页后清空筛选回到第 1 页
  pager.page.value = 3
  await nextTick()
  keyword.value = ''
  status.value = ''
  await nextTick()
  assert.equal(pager.page.value, 1)

  stop()
})

test('useLocalPagination：最后一页删掉最后一个退到上一页，不留空页；刷新未越界保持原页', async () => {
  const { all, pager, stop } = mountPagination(401)
  pager.page.value = 3
  await nextTick()
  assert.deepEqual(pager.items.value.map((s) => s.id), ['401'])

  // 401 → 400：第 3 页退到第 2 页，不留空页
  all.value = all.value.slice(0, 400)
  assert.equal(pager.items.value.length, 200)
  assert.equal(pager.items.value[199].id, '400')
  await nextTick()
  assert.equal(pager.page.value, 2)
  assert.equal(pager.showPagination.value, true)

  // 刷新后条数不变：保持在第 2 页
  all.value = makeSkus(400)
  await nextTick()
  assert.equal(pager.page.value, 2)

  // 201 → 200：第 2 页退到第 1 页且隐藏分页
  all.value = makeSkus(201)
  await nextTick()
  pager.page.value = 2
  all.value = all.value.slice(0, 200)
  assert.equal(pager.items.value.length, 200)
  await nextTick()
  assert.equal(pager.page.value, 1)
  assert.equal(pager.showPagination.value, false)

  // 删空到 0 条：留在第 1 页且不报错
  all.value = []
  await nextTick()
  assert.equal(pager.page.value, 1)
  assert.equal(pager.totalPages.value, 1)
  assert.deepEqual(pager.items.value, [])

  stop()
})
