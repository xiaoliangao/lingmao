import { download, http, upload, type RequestOptions } from '@/utils/request'
import type { DictOption, FileVO, PageResult } from '@/types/system'
import type { OcrTask } from '@/types/ocr'
import type { DocLog } from '@/types/biz'
import type {
  BomDefault, BomDefaultReq, BomImport, CraftImport, CraftStandard, CraftStandardForm, CraftStandardFromExcel, ExcelBook,
  PackFile, PublishProblem, SizePartOption, SizePartSuggest, StyleCostQuery, StyleCostRow,
  TechPackCost, TechPackDetail, TechPackOverview, TechPackSaveForm,
} from '@/types/techpack'
import type { PageParams } from './system'

/**
 * 资料包（docs/api/01-资料包.md）。没有自己的列表页：在款式详情里当页签（/styles/:id?tab=techpack&techPackId=&sub=）。
 * 权限码：看 techpack:pack:list，新建 / 修订 techpack:pack:add，改草稿 :edit，删草稿 :remove，生效 :publish；
 * 核价、导入时带单价和加工费要 techpack:cost:query
 */
const base = '/api/tech-packs'

export const techPackApi = {
  /** 一个款的全部版本、默认选哪版、能不能新建、新颜色未配料、资料包核价 */
  overview: (styleId: string) => http.get<TechPackOverview>(base, { styleId }),
  /** 一个版本：单头 + 物料清单、工艺单文件（核价另取） */
  get: (id: string) => http.get<TechPackDetail>(`${base}/${id}`),
  /** 新建下一版草稿（生产 BOM），返回 id。已经有草稿、款式停用了回 1000 */
  create: (styleId: string) => http.post<string>(base, { styleId }),
  /** 保存草稿：整版覆盖，返回新的 versionLock（"有修改时点生效"接着用它生效）。不是草稿了、versionLock 对不上回 1002 */
  save: (id: string, form: TechPackSaveForm) =>
    http.put<number>(`${base}/${id}`, {
      ...form,
      files: form.files.map(({ category, url, thumbUrl, name, size }) => ({ category, url, thumbUrl, name, size })),
    }),
  /** 删草稿（已生效、已作废的只能看） */
  remove: (id: string) => http.delete<void>(`${base}/${id}`),
  /**
   * 生效。检查没通过回 1000，data 是 PublishProblem[]（一次列全）：调的时候传 { silent: true }，
   * 出错自己用 showBizError 弹清单（照供应商"申请准入"的写法）
   */
  publish: (id: string, versionLock: number, options?: RequestOptions) => http.post<void>(`${base}/${id}/publish`, { versionLock }, options),
  /** 生效前检查（RFC 026 §1）：照生效的规则查已保存的内容，返回还要改的地方；不是草稿返回 [] */
  publishCheck: (id: string, options?: RequestOptions) => http.get<PublishProblem[]>(`${base}/${id}/publish-check`, undefined, options),
  /** 修订：复制出下一版草稿，返回新 id */
  revise: (id: string) => http.post<string>(`${base}/${id}/revise`),
  /** 几行 BOM 的默认值（供应商、损耗、来源、参考单价……），按请求的顺序返回 */
  bomDefaults: (id: string, items: BomDefaultReq[], options?: RequestOptions) => http.post<BomDefault[]>(`${base}/${id}/bom-defaults`, { items }, { ...options, readOnly: true }),
  /** 核价页签，colorId 不给 = 款式的第一个颜色。没有 techpack:cost:query 回 403 */
  cost: (id: string, colorId?: string) => http.get<TechPackCost>(`${base}/${id}/cost`, { colorId }),
  /** 这个版本的操作记录，新的在前 */
  logs: (id: string) => http.get<DocLog[]>(`${base}/${id}/logs`),
  /**
   * 从甲方的 BOM 表认出物料清单（只解析、不写库；只有草稿能调）。sheet 用第几张（从 0 起），不给 = 按款号、款名自动对；
   * picks 是人工挑的物料：Excel 行号 → 物料 id。文件打不开、认不出表头回 1000
   */
  bomImport: (id: string, file: File, sheet?: number | null, picks?: Record<number, string>) => {
    const query = new URLSearchParams()
    if (sheet != null) query.set('sheet', String(sheet))
    const pairs = Object.entries(picks ?? {}).map(([line, materialId]) => `${line}:${materialId}`)
    if (pairs.length) query.set('picks', pairs.join(','))
    const qs = query.toString()
    return upload<BomImport>(`${base}/${id}/bom-import${qs ? '?' + qs : ''}`, file)
  },
  /**
   * 照片、PDF 认 BOM 表（RFC 023 §3）：后端一页一页问模型，照原样抄成一张表给人核对，不写物料清单。
   * 只有草稿能调；AI 功能关着、没配识别模型回 1000。最多 10 个文件、20 页，慢的要几分钟
   */
  bomRecognize: (id: string, files: FileVO[], options?: RequestOptions) =>
    http.post<OcrTask>(`${base}/${id}/bom-recognize`, { files: files.map(({ url, name, size }) => ({ url, name, size })) }, { timeout: 300_000, ...options }),
  /** 核对好的表当成 Excel 的一张表导入（认表头、认物料和 bomImport 一样）；picks 的键是 rows 的行号（从 1 起） */
  bomImportTable: (id: string, taskId: string, rows: string[][], picks?: Record<number, string>) =>
    http.post<BomImport>(`${base}/${id}/bom-import-table`, { taskId, rows, picks: picks ?? {} }),
  /** 物料清单的部位下拉里新加一个（RFC 023 §17）：同名已有就返回已有的 */
  addBomPart: (label: string) => http.post<DictOption>(`${base}/bom-parts`, { label }),
  /** 一个版本的工艺单文件（生产单详情上发工厂用） */
  files: (id: string) => http.get<PackFile[]>(`${base}/${id}/files`),
  /** 工艺单页签上一个 Excel 的表格数据。不是 Excel 回 1000 */
  preview: (id: string, fileId: string) => http.get<ExcelBook>(`${base}/${id}/files/${fileId}/preview`),

  // ------------------------------------------------------------ 工艺单（RFC 033）
  /**
   * 从工艺单 Excel（xls、xlsx）认出尺寸表、工艺说明、包装方式：只解析、不写库，只有草稿能调。
   * table 用文件里第几张像尺寸表的表（CraftImport.tables 的 index），不给 = 第一张。
   * 认不出尺寸表不报错（notes 里说）；文件打不开、不是 Excel 回 1000
   */
  craftImport: (id: string, file: File, table?: number | null) =>
    upload<CraftImport>(`${base}/${id}/craft-import${table != null ? `?table=${table}` : ''}`, file),
  /** 导出工艺单 Excel（尺寸表、车间缝制、后道三页），按已保存的内容。生产单上用锁定版本的 id */
  craftExcel: (id: string) => download(`${base}/${id}/craft-excel`),
  /** 导出工艺单 PDF（和 Excel 一样三页），按已保存的内容；withBom 带物料清单（不带价格）。草稿也能导，页脚写"草稿" */
  craftPdf: (id: string, withBom = false) => download(`${base}/${id}/craft-pdf`, { withBom }),
  /** 加部位的下拉：以前工艺单里用过的部位，按用过的款数排 */
  sizeParts: (keyword?: string) => http.get<SizePartOption[]>(`${base}/size-parts`, { keyword }),
  /** 尺寸表空着时，同品类上一款的部位（只有部位、方法、公差）；没有返回 null */
  sizePartsSuggest: (id: string) => http.get<SizePartSuggest | null>(`${base}/${id}/size-parts-suggest`),
}

/** 工艺单的公司标准（RFC 033 §6）：看要 techpack:pack:list，改要 techpack:craft:standard */
export const craftStandardApi = {
  get: () => http.get<CraftStandard>('/api/craft-standard'),
  save: (form: CraftStandardForm) => http.put<void>('/api/craft-standard', form),
  /** 从一份工艺单 Excel 取各段文字，不写库 */
  fromExcel: (file: File) => upload<CraftStandardFromExcel>('/api/craft-standard/from-excel', file),
}

/** 按款看成本（/costing，要 techpack:cost:query） */
export const styleCostApi = {
  page: (params: PageParams & StyleCostQuery) => http.get<PageResult<StyleCostRow>>('/api/style-costs', params),
}
