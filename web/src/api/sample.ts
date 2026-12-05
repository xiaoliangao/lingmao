import { http, snapshotRequestBody, type RequestOptions } from '@/utils/request'
import type { PageResult, FileVO } from '@/types/system'
import type { Attachment, DocActionReq } from '@/types/biz'
import type { SampleColorAlias, SampleDetail, SampleForm, SampleQuery, SampleRow, SampleStyleDraft } from '@/types/sample'
import type { StyleCreateResult } from '@/types/style'
import type { StyleCreateForm } from './style'
import { attachmentBody } from './basic'
import type { PageParams } from './system'

/** 样衣（研发打样精简版，docs/api/12-研发打样.md，RFC 021） */

const base = '/api/samples'

export const sampleApi = {
  /** 要 dev:sample:list */
  page: (params: PageParams & SampleQuery) => http.get<PageResult<SampleRow>>(base, params),
  get: (id: string) => http.get<SampleDetail>(`${base}/${id}`),
  /** 新建：编 YY 号，开发中 */
  create: ({ images, version: _v, ...data }: SampleForm) =>
    http.post<{ id: string; code: string }>(base, snapshotRequestBody({ ...data, images: attachmentBody(images) })),
  /** 修改：整体覆盖、颜色整组替换，要带 version；返回新的 version */
  update: (id: string, { images: _i, ...data }: SampleForm) => http.put<number>(`${base}/${id}`, snapshotRequestBody(data)),
  /** 转过款的报 1005（只能淘汰） */
  remove: (id: string, options?: RequestOptions) => http.delete<void>(`${base}/${id}`, options),
  /** 淘汰，reason 必填 */
  eliminate: (id: string, body: DocActionReq, options?: RequestOptions) => http.post<void>(`${base}/${id}/eliminate`, snapshotRequestBody(body), options),
  /** 恢复：转过款的回到已转款 */
  restore: (id: string, body: DocActionReq) => http.post<void>(`${base}/${id}/restore`, snapshotRequestBody(body)),
  replaceImages: (id: string, files: FileVO[]) => http.put<Attachment[]>(`${base}/${id}/images`, attachmentBody(files)),
  /** 转成款式的预填（要 dev:sample:convert） */
  styleDraft: (id: string) => http.get<SampleStyleDraft>(`${base}/${id}/style-draft`),
  /** 别的样衣给这个颜色起过的名字，最近用的在前、最多 10 个（RFC 023 §11）；改名时给人挑 */
  colorNames: (colorId: string) => http.get<string[]>(`${base}/color-names`, { colorId }),
  /** 所有样衣上给颜色起过的名字（启用的颜色），最近的在前、最多 2000 条（RFC 024 §9）；选颜色时按名字搜。要 dev:sample:list */
  colorAliases: () => http.get<SampleColorAlias[]>(`${base}/color-aliases`),
  /** 转成款式：请求体同新建款式 */
  convert: (id: string, { images, colors, ...data }: StyleCreateForm) =>
    http.post<StyleCreateResult>(`${base}/${id}/convert`, {
      ...data,
      colors: colors.map(({ colorId, image }) => ({ colorId, image: image ? attachmentBody([image])[0] : null })),
      images: attachmentBody(images),
    }),
}
