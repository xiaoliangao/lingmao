import { download, http, type RequestOptions } from '@/utils/request'
import type { FileVO, PageResult } from '@/types/system'
import type { Attachment, DocLog } from '@/types/biz'
import type { SkuPrices, StyleCreateResult, StyleDetail, StylePickRow, StyleRow, StyleSku, StyleStatus, TechPackStatus } from '@/types/style'
import { attachmentBody } from './basic'
import type { PageParams } from './system'

/** 款式（RFC 005 §7）。会被批量条逐条调的动作多收一个 options，批量时传 { silent: true } */
const base = '/api/styles'

export interface StyleQuery {
  /** 款号、名称、简称；有空格 = 按几个款号查 */
  keyword?: string
  /** 含下级 */
  categoryId?: string
  styleClass?: string
  /** 品类线：几条线的人才有这个筛选（RFC 013 §2） */
  productLine?: string
  brand?: string
  year?: number
  season?: string
  wave?: string
  designerId?: string
  status?: StyleStatus
  techPackStatus?: TechPackStatus
  /** 有没有资料包草稿：true 只看有的（首页"资料包草稿 N"点进来），false 只看没有的；口径和首页一致（RFC 027） */
  packDraft?: boolean
  /** 导出选中的 */
  ids?: string[]
}

/** 新建、修改共用的列。保存是整体覆盖：没填的发 null */
export interface StyleForm {
  name: string
  aliasName: string | null
  styleClass: string
  brand: string
  categoryId: string | null
  year: number | null
  season: string
  wave: string | null
  styleTag: string | null
  series: string | null
  gender: string | null
  designerId: string | null
  patternMakerId: string | null
  source: string | null
  sizeGroupId: string | null
  composition: string | null
  execStandard: string | null
  safetyCategory: string | null
  defaultFactoryId: string | null
  /** yyyy-MM-dd */
  launchDate: string | null
  remark: string | null
}

/** 建款、加颜色时带的一个颜色：图选填，启用款式前补齐（RFC 028 §1.1） */
export interface StyleColorForm {
  colorId: string
  image: FileVO | null
}

/**
 * 新建多出来的：款号怎么来、第一批颜色（建款时就按 颜色 × 尺码组 生成 SKU，颜色图选填）、
 * 一组价格（生成的 SKU 都带上，RFC 023 §14）、其他图片（复制、样衣转款时带过来的，新建页不传）
 */
export interface StyleCreateForm extends StyleForm {
  codeMode: 'AUTO' | 'MANUAL'
  code: string | null
  colors: StyleColorForm[]
  prices: SkuPrices
  images: FileVO[]
}

/** 只发要改的价格：有的键才改，值 null 是清空 */
export type SkuPricePatch = Partial<SkuPrices>

const colorBody = (colors: StyleColorForm[]) => colors.map(({ colorId, image }) => ({ colorId, image: image ? attachmentBody([image])[0] : null }))

export const styleApi = {
  page: (params: PageParams & StyleQuery, options?: RequestOptions) => http.get<PageResult<StyleRow>>(base, params, options),
  get: (id: string) => http.get<StyleDetail>(`${base}/${id}`),
  logs: (id: string) => http.get<DocLog[]>(`${base}/${id}/logs`),
  /**
   * 自动款号预览：不占号，保存时才取。按管理后台 › 编码规则 里适用于这个大类的规则编（RFC 018 §4），
   * 规则里有哪一段后端才用哪个参数，都带上就行。设计师没编号、品类没填编码、今天流水满了回 1000，消息说清楚怎么办
   */
  codePreview: (p: { styleClass: string; designerId: string | null; brand: string; categoryId: string | null; year: number | null }) =>
    http.get<string>(`${base}/code-preview`, {
      styleClass: p.styleClass,
      designerId: p.designerId ?? undefined,
      brand: p.brand || undefined,
      categoryId: p.categoryId ?? undefined,
      year: p.year ?? undefined,
    }, { silent: true }),
  /** 选款式的弹窗：启用的款式（includeDraft 时草稿也列，录加工价用），关键字查款号、名称、简称、品牌；品类含下级（登录即可） */
  /** productLine：只列这条品类线的（订单已经有款了、计划用于的款） */
  pick: (params: PageParams & { keyword?: string; categoryId?: string; includeDraft?: boolean; productLine?: string }) =>
    http.get<PageResult<StylePickRow>>(`${base}/pick`, params),
  create: ({ images, colors, ...data }: StyleCreateForm) =>
    http.post<StyleCreateResult>(base, { ...data, colors: colorBody(colors), images: attachmentBody(images) }),
  /** 复制成新款（RFC 012 §5.4）：请求和新建一样；老款已生效的资料包复制成新款的草稿。要 style:style:add 和 techpack:pack:add */
  copy: (fromId: string, { images, colors, ...data }: StyleCreateForm) =>
    http.post<StyleCreateResult>(`${base}/${fromId}/copy`, { ...data, colors: colorBody(colors), images: attachmentBody(images) }),
  update: (id: string, data: StyleForm) => http.put<void>(`${base}/${id}`, data),
  remove: (id: string, options?: RequestOptions) => http.delete<void>(`${base}/${id}`, options),
  enable: (id: string, options?: RequestOptions) => http.post<void>(`${base}/${id}/enable`, undefined, options),
  disable: (id: string, options?: RequestOptions) => http.post<void>(`${base}/${id}/disable`, undefined, options),
  replaceImages: (id: string, files: FileVO[]) => http.put<Attachment[]>(`${base}/${id}/images`, attachmentBody(files)),
  /** 导出 SKU 价格：一个 SKU 一行、7 种价格（成本价看权限），筛选同列表（RFC 023 §14） */
  exportSkuPrices: (params: StyleQuery) => download(`${base}/sku-prices/export`, params, 'SKU价格.xlsx'),

  // ---------- 颜色、SKU ----------
  /** 加颜色：图选填，启用款式前补齐（RFC 028 §1.1） */
  addColors: (id: string, colors: StyleColorForm[]) => http.post<void>(`${base}/${id}/colors`, { colors: colorBody(colors) }),
  /** 换一个颜色的图；只能换不能删 */
  setColorImage: (id: string, colorId: string, file: FileVO) =>
    http.put<Attachment>(`${base}/${id}/colors/${colorId}/image`, { file: attachmentBody([file])[0] }),
  /** 传这个款上全部颜色的新顺序 */
  reorderColors: (id: string, colorIds: string[]) => http.put<void>(`${base}/${id}/colors/order`, { colorIds }),
  enableColor: (id: string, colorId: string) => http.post<void>(`${base}/${id}/colors/${colorId}/enable`),
  disableColor: (id: string, colorId: string) => http.post<void>(`${base}/${id}/colors/${colorId}/disable`),
  /** 只有还没生成 SKU 的颜色能去掉 */
  removeColor: (id: string, colorId: string) => http.delete<void>(`${base}/${id}/colors/${colorId}`),
  skus: (id: string) => http.get<StyleSku[]>(`${base}/${id}/skus`),
  /** 补齐没有的 SKU：只给了颜色就是这几个颜色 × 全部尺码，都不给 = 启用的颜色 × 尺码组（RFC 023 §13）；返回新生成了几个 */
  generateSkus: (id: string, pick?: { colorIds?: string[]; sizeCodes?: string[] }) =>
    http.post<number>(`${base}/${id}/skus/generate`, pick && (pick.colorIds?.length || pick.sizeCodes?.length) ? pick : undefined),
  /** 整体覆盖条码和价格：没给的价格清空；没有看成本权限时不发 costPrice，后端也会保留原值（RFC 023 §接口） */
  updateSku: (id: string, skuId: string, data: { barcode: string | null } & SkuPricePatch) => http.put<void>(`${base}/${id}/skus/${skuId}`, data),
  /** 批量设价：这几个 SKU 一起改，prices 里有的键才改（RFC 023 §13）；返回改了几个 */
  setSkuPrices: (id: string, skuIds: string[], prices: SkuPricePatch) =>
    http.put<number>(`${base}/${id}/skus/prices`, { skuIds, prices }),
  /** options：批量条逐条调时传 { silent: true }，失败由批量条汇总 */
  removeSku: (id: string, skuId: string, options?: RequestOptions) => http.delete<void>(`${base}/${id}/skus/${skuId}`, options),
  enableSku: (id: string, skuId: string, options?: RequestOptions) => http.post<void>(`${base}/${id}/skus/${skuId}/enable`, undefined, options),
  disableSku: (id: string, skuId: string, options?: RequestOptions) => http.post<void>(`${base}/${id}/skus/${skuId}/disable`, undefined, options),
  /**
   * 一步换尺码组（RFC 033 §3.1，上传工艺单认出尺码组不对时用）：一个事务里删掉全部 SKU、换尺码组、按启用的颜色重新生成 SKU，
   * 每个颜色原来几个 SKU 价格都一样的照带。要 style:style:edit 和 style:style:remove。
   * 有 SKU 删不掉（下过单、有库存）整个不换，回 1000 说原因；返回新生成了几个 SKU
   */
  switchSizeGroup: (id: string, sizeGroupId: string) => http.post<number>(`${base}/${id}/switch-size-group`, { sizeGroupId }),
}
