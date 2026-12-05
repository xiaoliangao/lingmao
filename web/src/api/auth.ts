import { http, request, type RequestOptions } from '@/utils/request'
import type { AssistantToken, TrialAccount, UserInfo } from '@/types/system'

export const authApi = {
  /**
   * 登录（RFC 024 §1）：rememberMe 为 true 时刷新会话 30 天、关掉浏览器还在；false 时 12 小时、关掉浏览器就没了。
   * 系统不存密码，密码交给浏览器自己记
   */
  login: (username: string, password: string, rememberMe: boolean) => http.post<string>('/api/auth/login', { username, password, rememberMe }),
  me: () => http.get<UserInfo>('/api/auth/me'),
  logout: () => request<void>({ url: '/api/auth/logout', method: 'post', data: {}, withCredentials: true, headers: { 'X-Requested-With': 'XMLHttpRequest' } }),
  /** 换一张给智能助手用的只读令牌（要 assistant:chat:use；AI 功能关着回 403）。助手卡片传 silent，出错自己显示 */
  assistantToken: (options?: RequestOptions) => http.post<AssistantToken>('/api/auth/assistant-token', {}, { ...options, readOnly: true }),
  /** 试用环境能切换到的测试账号（features.switchUser 为 true 才有；没开回 403） */
  trialAccounts: () => http.get<TrialAccount[]>('/api/auth/trial-accounts'),
  /** 换成这个测试账号，不用密码：当前登录作废，返回新的 token（刷新 Cookie 也换了），调完整页重新载入 */
  switchTrialAccount: (id: string) =>
    request<string>({ url: `/api/auth/trial-accounts/${id}/switch`, method: 'post', data: {}, withCredentials: true, headers: { 'X-Requested-With': 'XMLHttpRequest' } }),
  /** 自己改密码：旧密码不对返回 1000，新密码不到 8 位返回 400 */
  changePassword: (data: { oldPassword: string; newPassword: string }) => http.put<void>('/api/auth/password', data),
}
