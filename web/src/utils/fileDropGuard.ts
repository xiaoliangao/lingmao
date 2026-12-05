/**
 * 全局拖放兜底（RFC 028 #13）：从电脑拖文件到页面上、但没落进任何拖放区就松手时，
 * 拦下浏览器默认行为（防止整页被换成那个文件、冲掉填了一半的表单），并提示一句。
 * 保持纯逻辑、不引 Element Plus，node --test 能直接测。
 */

export interface DragEventLike {
  type: string
  defaultPrevented: boolean
  preventDefault(): void
  dataTransfer?: {
    types?: ArrayLike<string> | Iterable<string> | null
    dropEffect?: string
  } | null
}

export interface DropGuardTarget {
  addEventListener(type: 'dragover', listener: (event: DragEvent) => void): void
  addEventListener(type: 'drop', listener: (event: DragEvent) => void): void
  removeEventListener(type: 'dragover', listener: (event: DragEvent) => void): void
  removeEventListener(type: 'drop', listener: (event: DragEvent) => void): void
}

/** 没落进任何拖放区时的统一提示 */
export const FILE_DROP_GUARD_HINT = '这里不能放文件，请拖到虚线框里再松开'

/** 是不是从电脑里拖进来的文件（页内拖文字、拖表格行不管） */
export function isFileDragEvent(event: Pick<DragEventLike, 'dataTransfer'>): boolean {
  const types = event.dataTransfer?.types
  if (!types) return false
  return Array.from(types).includes('Files')
}

/**
 * 要不要由全局兜底接住这条 dragover / drop：
 * - 只管从电脑拖进来的文件
 * - 已经被拖放区（useFileDrop、el-upload drag）preventDefault 过的不管
 */
export function shouldGuardFileDrop(event: Pick<DragEventLike, 'defaultPrevented' | 'dataTransfer'>): boolean {
  return !event.defaultPrevented && isFileDragEvent(event)
}

/**
 * 处理一条冒泡到 window 的 dragover / drop：
 * - 未被处理的文件 dragover：preventDefault() 且把 dropEffect 设成 'none'（鼠标显示不能放）
 * - 未被处理的文件 drop：preventDefault()，返回 true 表示这次松手应该提示一句
 */
export function handleUnhandledFileDrop(event: DragEventLike): boolean {
  if ((event.type !== 'dragover' && event.type !== 'drop') || !shouldGuardFileDrop(event)) return false
  event.preventDefault()
  if (event.type === 'dragover') {
    if (event.dataTransfer) event.dataTransfer.dropEffect = 'none'
    return false
  }
  return true
}

/**
 * 装在 window 冒泡阶段：拖放区先处理并 preventDefault，这里只接住没被处理的。
 * 同一条 drop 事件已 preventDefault 后不会再触发第二次；返回卸载函数。
 */
export function installFileDropGuard(
  win: DropGuardTarget,
  onRejected?: (message: string) => void,
): () => void {
  const onDragOver = (event: DragEvent) => {
    handleUnhandledFileDrop(event)
  }
  const onDrop = (event: DragEvent) => {
    if (handleUnhandledFileDrop(event)) {
      onRejected?.(FILE_DROP_GUARD_HINT)
    }
  }
  win.addEventListener('dragover', onDragOver)
  win.addEventListener('drop', onDrop)
  return () => {
    win.removeEventListener('dragover', onDragOver)
    win.removeEventListener('drop', onDrop)
  }
}
