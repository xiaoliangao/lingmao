import { ref } from 'vue'
import { ElMessage } from 'element-plus'

/**
 * 把文件从电脑上直接拖到某一块上传（RFC 024 §4）。拖着文件经过时 dragging 为 true，盖一层虚线框（.drop-mask，样式在 base.css）；
 * 松开后把收的文件交给 onFiles，由那一块照点"上传"一样查大小、个数、再传。accept 不收的挑出来提示一句。
 * 只认从电脑里拖进来的文件：页面里拖文字、拖表格行不管；在子元素之间移动不会闪。
 *
 *   const drop = useFileDrop({ accept: ACCEPT, disabled: () => props.disabled, full: () => full.value, onFiles: (files) => files.forEach(uploadOne) })
 *
 *   <div class="files" :class="{ dragging: drop.dragging.value }" v-on="drop.listeners">
 *     …
 *     <div v-if="drop.dragging.value" class="drop-mask">{{ full ? '放不下了' : '松开就上传' }}</div>
 *   </div>
 *
 * 那一块的根元素要 position: relative（遮罩照它铺满）。里面别再放 el-upload 的 drag 区，不然一次松手传两遍。
 * 没落进任何拖放区的文件松手时，由全局兜底（utils/fileDropGuard.ts，在 main.ts 装在 window 上）拦下并提示，避免浏览器把整页换成那个文件
 */
export interface FileDropOptions {
  /** 和文件选择框的 accept 一样写："image/*" 按大类、"image/png" 按类型、".pdf" 按扩展名，逗号隔开；不传 = 都交给 onFiles 自己查 */
  accept?: string
  disabled?: () => boolean
  /** 满了：鼠标显示不能放，松开也不收（遮罩的字由那一块自己写） */
  full?: () => boolean
  onFiles: (files: File[]) => void
}

/** accept 里有没有这个文件，规则和文件选择框一样 */
export function acceptsFile(accept: string, file: File): boolean {
  const rules = accept.split(',').map((r) => r.trim().toLowerCase()).filter(Boolean)
  if (!rules.length) return true
  const name = file.name.toLowerCase()
  const type = (file.type || '').toLowerCase()
  return rules.some((r) => (r.startsWith('.') ? name.endsWith(r) : r.endsWith('/*') ? type.startsWith(r.slice(0, -1)) : type === r))
}

export function useFileDrop(options: FileDropOptions) {
  const dragging = ref(false)
  /** 拖着文件进了几层子元素：dragleave 在子元素之间移动也会触发，数到 0 才算真离开 */
  let depth = 0
  const off = () => options.disabled?.() ?? false
  const isFileDrag = (e: DragEvent) => Array.from(e.dataTransfer?.types ?? []).includes('Files')

  const listeners = {
    dragenter(e: DragEvent) {
      if (off() || !isFileDrag(e)) return
      depth++
      dragging.value = true
    },
    dragover(e: DragEvent) {
      if (off() || !isFileDrag(e)) return
      e.preventDefault()
      if (e.dataTransfer) e.dataTransfer.dropEffect = options.full?.() ? 'none' : 'copy'
    },
    dragleave(e: DragEvent) {
      if (off() || !isFileDrag(e)) return
      depth = Math.max(0, depth - 1)
      if (!depth) dragging.value = false
    },
    drop(e: DragEvent) {
      if (off() || !isFileDrag(e)) return
      e.preventDefault()
      depth = 0
      dragging.value = false
      if (options.full?.()) return
      const files = Array.from(e.dataTransfer?.files ?? [])
      const accept = options.accept
      const taken = accept ? files.filter((f) => acceptsFile(accept, f)) : files
      const refused = files.filter((f) => !taken.includes(f)).map((f) => f.name)
      if (refused.length) ElMessage.warning(`这里不收这种文件：${refused.join('、')}`)
      if (taken.length) options.onFiles(taken)
    },
  }

  return { dragging, listeners }
}
