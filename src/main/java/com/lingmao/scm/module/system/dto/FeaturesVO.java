package com.lingmao.scm.module.system.dto;

/**
 * 登录信息里的功能开关（/api/auth/me 的 features）：前端只用来决定入口显示不显示，真正的拦截在后端。
 * ai：AI 功能统一开关（RFC 017 §3.7）。改了以后，别人刷新页面或重新登录才看到。
 * switchUser：出不出「切换账号」——试用环境配了测试账号的登录名开头（SCM_TRIAL_SWITCH_PREFIX），而且这个人是超级管理员或测试账号。
 * dingtalkBind：出不出「绑定钉钉」——钉钉机器人开着、钉钉参数配好了（RFC 035 §3.2），工厂账号不出
 */
public record FeaturesVO(boolean ai, boolean switchUser, boolean dingtalkBind) {
}
