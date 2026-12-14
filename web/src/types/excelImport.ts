// Excel 导入：先认出来，在页面上改，再导（RFC 034，docs/api/README.md §3.8）。
// 10 处用 ImportDialog 的导入共用：预览 POST 到 importUrl 把末尾的 /import 换成 /import-preview（查询串照带），
// 改好的表 POST 到原来的 importUrl（JSON）。

/** 一处问题或一条提示，和 1003 的错误清单一样。row 是 Excel 里的行号（表头是第 1 行），0 说的是整张表；column 是字段名 */
export interface ImportIssue {
  /** 几张表的导入才有：这个导入里那张表的名字（物料信息、物料信息SKU……） */
  sheet?: string
  row: number
  column?: string
  message: string
}

/** 这个导入要的一个字段，照模板的顺序 */
export interface ImportField {
  /** 字段名 = 模板的表头（不带 *），也是 rows[].cells 的键 */
  name: string
  required: boolean
  /** text 文字、integer 整数、decimal 数字、date 日期（YYYY-MM-DD）、choice 从 options 里挑（填显示的字） */
  kind: 'text' | 'integer' | 'decimal' | 'date' | 'choice'
  /** choice 的选项（显示的字）；别的类型是 [] */
  options: string[]
  /** 核对用的隐藏列（日常盘点表的「盘点校验码」）：预览表里不显示、不能改，值原样带回去 */
  hidden: boolean
}

/** 文件里的一列 */
export interface ImportSourceColumn {
  /** 第几列，从 0 起 */
  index: number
  /** 表头的字；两行表头是"上一行 / 这一行" */
  header: string
  /** 对上的字段名；没用上是 null */
  field: string | null
}

/** 认出来的一行 */
export interface ImportPreviewRow {
  /** Excel 里的行号；改好的表发回去时原样带上，问题按它标回格子 */
  row: number
  /** 字段名 → 格子的字（公式取 Excel 存下的结果，数字按显示的字，竖着合并的每行都有）；空着的不出现 */
  cells: Record<string, string>
}

export interface ImportPreviewSheet {
  /** 这张表在这个导入里叫什么；一张表的导入是 null */
  name: string | null
  /** 认的是文件里哪一页；可有可无的表文件里没有时是 null */
  sourceSheet: string | null
  /** 文件里还有哪几页，能换（带 options.sheets[name].sourceSheet 再认） */
  otherSheets: string[]
  /** 表头在第几行（Excel 行号）；没认出表头是 0，rows 是空的 */
  headerRow: number
  /** 可有可无的表（物料的 SKU、多单位……） */
  optional: boolean
  fields: ImportField[]
  columns: ImportSourceColumn[]
  rows: ImportPreviewRow[]
  /** 跳过的行：合计、小计、总计 */
  skipped: { row: number; text: string }[]
}

/** POST …/import-preview 的返回：只认、只查，不写库 */
export interface ImportPreview {
  sheets: ImportPreviewSheet[]
  /** 认出来的那几句，后端拼好，照顺序显示：ok 打勾、info 灰点、warn 琥珀 */
  notes: { level: 'ok' | 'info' | 'warn'; text: string }[]
  /** 照这个导入的全部规则查出来的问题（含库里重复、引用的东西不在）；空的就是能导 */
  errors: ImportIssue[]
}

/**
 * 预览的选项：multipart 里的 options 字段（JSON 字符串），不给 = 全自动认。
 * sheets 的键是 ImportPreviewSheet.name（一张表的导入用 ""）；mapping 是 字段名 → 文件里第几列（从 0 起），null = 不导这个字段
 */
export interface ImportPreviewOptions {
  sheets?: Record<string, { sourceSheet?: string; mapping?: Record<string, number | null> }>
}

/** 页面上改好的表：POST 到原来的 importUrl，Content-Type: application/json */
export interface ImportTableForm {
  sheets: { name: string | null; rows: ImportPreviewRow[] }[]
  /** 原来和文件一起放在表单里的字段（账号导入的初始密码） */
  fields?: Record<string, string>
}
