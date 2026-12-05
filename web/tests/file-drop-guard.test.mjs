import assert from 'node:assert/strict'
import test from 'node:test'
import {
  FILE_DROP_GUARD_HINT,
  handleUnhandledFileDrop,
  installFileDropGuard,
  isFileDragEvent,
  shouldGuardFileDrop,
} from '../src/utils/fileDropGuard.ts'

function fakeEvent(type, { types = ['Files'], defaultPrevented = false, dropEffect = 'copy', hasTransfer = true } = {}) {
  let preventCount = 0
  const event = {
    type,
    defaultPrevented,
    dataTransfer: hasTransfer ? { types, dropEffect } : null,
    preventDefault() {
      preventCount++
      event.defaultPrevented = true
    },
    get preventCount() {
      return preventCount
    },
  }
  return event
}

function fakeWindow() {
  const listeners = { dragover: [], drop: [] }
  return {
    addEventListener(type, fn) {
      listeners[type].push(fn)
    },
    removeEventListener(type, fn) {
      listeners[type] = listeners[type].filter((item) => item !== fn)
    },
    dispatch(event) {
      for (const fn of [...listeners[event.type]]) fn(event)
    },
  }
}

test('页内拖文字或没有文件类型时不管，不拦也不改 dropEffect', () => {
  const textOver = fakeEvent('dragover', { types: ['text/plain', 'text/html'], dropEffect: 'move' })
  const textDrop = fakeEvent('drop', { types: ['text/plain'] })
  const emptyOver = fakeEvent('dragover', { hasTransfer: false })

  assert.equal(isFileDragEvent(textOver), false)
  assert.equal(shouldGuardFileDrop(textOver), false)
  assert.equal(handleUnhandledFileDrop(textOver), false)
  assert.equal(textOver.preventCount, 0)
  assert.equal(textOver.dataTransfer.dropEffect, 'move')

  assert.equal(handleUnhandledFileDrop(textDrop), false)
  assert.equal(textDrop.preventCount, 0)

  assert.equal(handleUnhandledFileDrop(emptyOver), false)
  assert.equal(emptyOver.preventCount, 0)
})

test('已经被拖放区（useFileDrop、el-upload drag）preventDefault 过的事件不管', () => {
  const handledOver = fakeEvent('dragover', { defaultPrevented: true, dropEffect: 'copy' })
  const handledDrop = fakeEvent('drop', { defaultPrevented: true })

  assert.equal(shouldGuardFileDrop(handledOver), false)
  assert.equal(handleUnhandledFileDrop(handledOver), false)
  assert.equal(handledOver.preventCount, 0)
  assert.equal(handledOver.dataTransfer.dropEffect, 'copy')

  assert.equal(shouldGuardFileDrop(handledDrop), false)
  assert.equal(handleUnhandledFileDrop(handledDrop), false)
  assert.equal(handledDrop.preventCount, 0)
})

test('未被处理的文件 dragover 被拦住并把 dropEffect 设成 none，且不提示', () => {
  const win = fakeWindow()
  const hints = []
  installFileDropGuard(win, (msg) => hints.push(msg))

  const over1 = fakeEvent('dragover', { dropEffect: 'copy' })
  const over2 = fakeEvent('dragover', { types: { 0: 'Files', length: 1 }, dropEffect: 'copy' })
  win.dispatch(over1)
  win.dispatch(over2)

  assert.equal(over1.preventCount, 1)
  assert.equal(over1.defaultPrevented, true)
  assert.equal(over1.dataTransfer.dropEffect, 'none')
  assert.equal(over2.preventCount, 1)
  assert.equal(over2.dataTransfer.dropEffect, 'none')
  assert.deepEqual(hints, [])
})

test('未被处理的文件 drop 被拦住并提示一次，同一次松手不会重复提示', () => {
  const win = fakeWindow()
  const hints = []
  // 就算不小心装了两次，或者同一条 drop 经过两个监听，一次松手也只提示一次
  const stop1 = installFileDropGuard(win, (msg) => hints.push(msg))
  const stop2 = installFileDropGuard(win, (msg) => hints.push(msg))

  const drop = fakeEvent('drop', { types: ['Files'] })
  win.dispatch(drop)

  assert.equal(drop.preventCount, 1)
  assert.equal(drop.defaultPrevented, true)
  assert.deepEqual(hints, [FILE_DROP_GUARD_HINT])

  // 再次对同一个已拦下的 drop 事件分发也不再提示
  win.dispatch(drop)
  assert.deepEqual(hints, [FILE_DROP_GUARD_HINT])

  // 卸载后不再拦截或提示
  stop1()
  stop2()
  const after = fakeEvent('drop')
  win.dispatch(after)
  assert.equal(after.preventCount, 0)
  assert.deepEqual(hints, [FILE_DROP_GUARD_HINT])
})
