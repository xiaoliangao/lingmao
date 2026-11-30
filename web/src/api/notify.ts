import { http } from '@/utils/request'
import type { PageParams } from '@/api/system'
import type { PageResult } from '@/types/system'
import type {
  DingTalkConfig, DingTalkConfigForm, DingTalkMember, DingTalkUsers, NotifyEvent, NotifyMessageQuery, NotifyMessageRow, NotifySettings,
} from '@/types/notify'

/** 管理后台 › 消息推送（RFC 019 §4）：只给超级管理员 */
export const notifyApi = {
  settings: () => http.get<NotifySettings>('/api/admin/notify'),
  /** 勾上的种类，空 = 都不推 */
  setEvents: (events: NotifyEvent[]) => http.put<NotifySettings>('/api/admin/notify/events', { events }),
  messages: (params: NotifyMessageQuery & PageParams) => http.get<PageResult<NotifyMessageRow>>('/api/admin/notify/messages', params),
  retry: (id: string) => http.post<void>(`/api/admin/notify/messages/${id}/retry`),
  /** 钉钉应用的参数（RFC 022 §3）：管理后台填的优先，没填用部署配置 */
  dingTalk: () => http.get<DingTalkConfig>('/api/admin/notify/dingtalk'),
  /** 保存前后端先去钉钉验一下，不认的报 1000（钉钉的原话）；空的 Secret 是不改 */
  saveDingTalk: (form: DingTalkConfigForm) =>
    http.put<DingTalkConfig>('/api/admin/notify/dingtalk', {
      clientId: form.clientId.trim(),
      clientSecret: form.clientSecret.trim() || null,
      agentId: form.agentId.trim() || null,
      robotCode: form.robotCode.trim() || null,
    }),
  /** 清掉管理后台填的，回到部署配置里的 */
  clearDingTalk: () => http.delete<DingTalkConfig>('/api/admin/notify/dingtalk'),
  /** 给自己发一条测试消息，返回"已发到 xx 的钉钉" */
  test: () => http.post<string>('/api/admin/notify/test'),
  /** 各账号对上了钉钉里的谁（RFC 022 §3.1，按名字对）；钉钉通讯录取不到时照样列，原因在 directoryError */
  dingTalkUsers: () => http.get<DingTalkUsers>('/api/admin/notify/dingtalk/users'),
  /** 还没对上的按名字对一遍（拉最新的通讯录）；钉钉报错 1000 */
  matchDingTalkUsers: () => http.post<DingTalkUsers>('/api/admin/notify/dingtalk/users/match'),
  /** 应用通讯录范围里的人，手动选用 */
  dingTalkMembers: () => http.get<DingTalkMember[]>('/api/admin/notify/dingtalk/members'),
  bindDingTalkUser: (userId: string, dingUserId: string) => http.put<void>(`/api/admin/notify/dingtalk/users/${userId}`, { dingUserId }),
  /** 解除；下次发消息时又按名字对 */
  unbindDingTalkUser: (userId: string) => http.delete<void>(`/api/admin/notify/dingtalk/users/${userId}`),
}
