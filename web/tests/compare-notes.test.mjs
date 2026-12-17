import assert from 'node:assert/strict'
import test from 'node:test'
import {
  buildCompareNoteBaseline,
  buildCompareNotePatch,
  compareBatchOf,
  formatConflictPositions,
  hasDirtyCompareNotes,
  isCompareBatchChanged,
  mergeCompareNotes,
} from '../src/views/settle/statement/compareNotes.ts'

test('批次变化判断：首次加载不变，清空/时间变化/文件名变化/key 全换为变，重排与部分重叠为不变', () => {
  const b1 = compareBatchOf({
    comparedAt: '2026-12-17T10:00:00+08:00',
    fileName: 'a.xlsx',
    rows: [{ key: 'b1-1' }, { key: 'b1-2' }],
  })
  assert.equal(isCompareBatchChanged(null, b1), false)
  assert.equal(isCompareBatchChanged(b1, null), true)
  assert.equal(isCompareBatchChanged(b1, { ...b1, comparedAt: '2026-12-17T10:01:00+08:00' }), true)
  assert.equal(isCompareBatchChanged(b1, { ...b1, fileName: 'b.xlsx' }), true)
  assert.equal(isCompareBatchChanged(b1, { ...b1, keys: ['b2-1', 'b2-2'] }), true)
  assert.equal(isCompareBatchChanged(b1, { ...b1, keys: ['b1-2', 'b1-1'] }), false)
  assert.equal(isCompareBatchChanged(b1, { ...b1, keys: ['b1-1'] }), false)
  assert.equal(isCompareBatchChanged(b1, { ...b1, keys: [] }), false)
})

test('换文件或批次变了：即使旧 key 撞号也不放回，且只统计真正改过的草稿条数', () => {
  const baseline = buildCompareNoteBaseline([
    { key: '1', note: null },
    { key: '2', note: '已存' },
    { key: '3', note: '' },
  ])
  const drafts = { '1': 'reason-A', '2': '已存', '3': '' }
  const nextRows = [
    { key: '1', note: null },
    { key: '2', note: '新批次说明' },
  ]
  const merged = mergeCompareNotes({ baseline, drafts, nextRows, batchChanged: true })
  assert.deepEqual(merged.notes, { '1': '', '2': '新批次说明' })
  assert.deepEqual(merged.baseline, { '1': '', '2': '新批次说明' })
  assert.deepEqual(merged.conflictKeys, [])
  assert.equal(merged.keptCount, 0)
  assert.equal(merged.droppedCount, 1)
  assert.equal(hasDirtyCompareNotes(nextRows, merged.notes, merged.baseline), false)
})

test('比对结果被清掉时：不放回草稿并准确计数', () => {
  const baseline = { 'b1-1': '', 'b1-2': '' }
  const drafts = { 'b1-1': 'a', 'b1-2': 'b' }
  const merged = mergeCompareNotes({ baseline, drafts, nextRows: [], batchChanged: true })
  assert.deepEqual(merged.notes, {})
  assert.equal(merged.keptCount, 0)
  assert.equal(merged.droppedCount, 2)
})

test('同批次行序变化：按 key 只放回改过的草稿，未改过的取服务器最新值', () => {
  const baseline = { 'b1-1': '', 'b1-2': 'old-B' }
  const drafts = { 'b1-1': 'my-A', 'b1-2': 'old-B' }
  const nextRows = [
    { key: 'b1-2', note: 'bob-B' },
    { key: 'b1-1', note: null },
  ]
  const merged = mergeCompareNotes({ baseline, drafts, nextRows, batchChanged: false })
  assert.deepEqual(merged.notes, { 'b1-1': 'my-A', 'b1-2': 'bob-B' })
  assert.deepEqual(merged.conflictKeys, [])
  assert.equal(merged.keptCount, 1)
  assert.equal(merged.droppedCount, 0)
})

test('不同人改不同行：乙刚存的 B 不被甲的空旧值盖掉，保存只提交甲改的 A', () => {
  const baseline = buildCompareNoteBaseline([
    { key: 'b1-1', note: null },
    { key: 'b1-2', note: null },
  ])
  const drafts = { 'b1-1': '  reason-A  ', 'b1-2': '' }
  const nextRows = [
    { key: 'b1-1', note: null },
    { key: 'b1-2', note: 'reason-B' },
  ]
  const merged = mergeCompareNotes({ baseline, drafts, nextRows, batchChanged: false })
  assert.deepEqual(merged.notes, { 'b1-1': '  reason-A  ', 'b1-2': 'reason-B' })
  assert.deepEqual(merged.conflictKeys, [])
  assert.equal(hasDirtyCompareNotes(nextRows, merged.notes, merged.baseline), true)

  const patch = buildCompareNotePatch(nextRows, merged.notes, merged.baseline)
  assert.deepEqual(patch, [{ key: 'b1-1', note: 'reason-A' }])
})

test('同一行两人都改且不同：标出冲突并保留我的草稿，基准更新为服务器最新', () => {
  const baseline = { 'b1-1': 'v0', 'b1-2': '' }
  const drafts = { 'b1-1': 'my-A', 'b1-2': 'my-B' }
  const nextRows = [
    { key: 'b1-1', note: 'bob-A' },
    { key: 'b1-2', note: '' },
  ]
  const merged = mergeCompareNotes({ baseline, drafts, nextRows, batchChanged: false })
  assert.deepEqual(merged.conflictKeys, ['b1-1'])
  assert.equal(merged.notes['b1-1'], 'my-A')
  assert.equal(merged.baseline['b1-1'], 'bob-A')
  assert.equal(merged.notes['b1-2'], 'my-B')
  assert.equal(merged.keptCount, 2)
  assert.equal(merged.droppedCount, 0)
})

test('同一行两人都改成相同内容：不算冲突且无需再提交', () => {
  const baseline = { 'b1-1': '' }
  const drafts = { 'b1-1': 'same' }
  const nextRows = [{ key: 'b1-1', note: 'same' }]
  const merged = mergeCompareNotes({ baseline, drafts, nextRows, batchChanged: false })
  assert.deepEqual(merged.conflictKeys, [])
  assert.equal(merged.keptCount, 0)
  assert.deepEqual(buildCompareNotePatch(nextRows, merged.notes, merged.baseline), [])
})

test('清空已有说明：视为改动；对方未改提交 null，对方已改则标冲突并保留空值', () => {
  const baseline = { 'b1-1': 'old', 'b1-2': 'old2' }
  const drafts = { 'b1-1': '', 'b1-2': '' }
  const nextRows = [
    { key: 'b1-1', note: 'old' },
    { key: 'b1-2', note: 'bob-updated' },
  ]
  const merged = mergeCompareNotes({ baseline, drafts, nextRows, batchChanged: false })
  assert.deepEqual(merged.conflictKeys, ['b1-2'])
  assert.equal(merged.notes['b1-1'], '')
  assert.equal(merged.notes['b1-2'], '')
  assert.deepEqual(buildCompareNotePatch(nextRows, merged.notes, merged.baseline), [
    { key: 'b1-1', note: null },
    { key: 'b1-2', note: null },
  ])
})

test('同批次下草稿 key 不在新结果里：丢弃并计入 droppedCount；忽略不在基准里的未知 key', () => {
  const baseline = { 'b1-1': '', 'b1-2': '' }
  const drafts = { 'b1-1': 'keep', 'b1-2': 'gone', 'unknown': 'ignore' }
  const nextRows = [{ key: 'b1-1', note: '' }]
  const merged = mergeCompareNotes({ baseline, drafts, nextRows, batchChanged: false })
  assert.deepEqual(merged.notes, { 'b1-1': 'keep' })
  assert.equal(merged.keptCount, 1)
  assert.equal(merged.droppedCount, 1)
  assert.equal(Object.hasOwn(merged.notes, 'unknown'), false)
})

test('传入稀疏 drafts 仅合并改动项，不会误清空未传入的已存说明', () => {
  const baseline = { 'b1-1': '', 'b1-2': 'saved' }
  const drafts = { 'b1-1': 'edited' }
  const nextRows = [
    { key: 'b1-1', note: '' },
    { key: 'b1-2', note: 'bob-new' },
  ]
  const merged = mergeCompareNotes({ baseline, drafts, nextRows, batchChanged: false })
  assert.deepEqual(merged.notes, { 'b1-1': 'edited', 'b1-2': 'bob-new' })
  assert.deepEqual(merged.conflictKeys, [])
})

test('批量填说明后：只提交相对基准实际改动的行，未改行与已同值行不提交', () => {
  const rows = [
    { key: 'b1-1', note: '' },
    { key: 'b1-2', note: '统一说明' },
    { key: 'b1-3', note: '别人刚存的' },
  ]
  const baseline = buildCompareNoteBaseline(rows)
  const notes = { ...baseline, 'b1-1': '统一说明', 'b1-2': '统一说明' }
  assert.deepEqual(buildCompareNotePatch(rows, notes, baseline), [
    { key: 'b1-1', note: '统一说明' },
  ])
})

test('formatConflictPositions：单处、多处及超过上限截断', () => {
  const rows = [{ key: 'k1' }, { key: 'k2' }, { key: 'k3' }, { key: 'k4' }, { key: 'k5' }]
  assert.equal(formatConflictPositions(rows, ['k2']), '2')
  assert.equal(formatConflictPositions(rows, ['k1', 'k3', 'k5']), '1、3、5')
  assert.equal(formatConflictPositions(rows, ['k1', 'k2', 'k4', 'k5']), '1、2、4 等 4')
  assert.equal(formatConflictPositions(rows, ['missing']), '')
})
