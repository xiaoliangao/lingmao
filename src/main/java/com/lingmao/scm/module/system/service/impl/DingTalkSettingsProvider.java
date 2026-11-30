package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkSettings;
import com.lingmao.scm.common.dingtalk.DingTalkSettingsSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 钉钉参数从哪来（RFC 022 §3）：管理后台 › 消息推送里填了的用它（sys_integration 的 DINGTALK 行），
 * 没填用部署配置的 {@code SCM_DINGTALK_APP_KEY}、{@code SCM_DINGTALK_APP_SECRET}、{@code SCM_DINGTALK_AGENT_ID}。
 * 管理后台填的 Secret 解不开（换了 JWT_SECRET）时 Secret 当空，算没配好，页面上提示重填；不退回部署配置，免得悄悄换了一个应用发
 */
@Slf4j
@Component
class DingTalkSettingsProvider implements DingTalkSettingsSource {

    private final IntegrationStore store;
    private final DingTalkSettings env;

    DingTalkSettingsProvider(IntegrationStore store,
                             @Value("${scm.dingtalk.app-key:}") String appKey,
                             @Value("${scm.dingtalk.app-secret:}") String appSecret,
                             @Value("${scm.dingtalk.agent-id:}") String agentId) {
        this.store = store;
        this.env = new DingTalkSettings(appKey, appSecret, agentId(agentId, "SCM_DINGTALK_AGENT_ID"), null);
    }

    /** AgentId 是一串数字；填错了不让应用起不来，当没填（用机器人发），日志里说一声 */
    static Long agentId(String raw, String where) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(raw.strip());
        } catch (NumberFormatException e) {
            log.warn("dingtalk_agent_id_invalid：{} 应该是一串数字，先按没填（机器人单聊）发", where);
            return null;
        }
    }

    @Override
    public DingTalkSettings current() {
        return admin().orElse(env);
    }

    /** 管理后台填的；没填是空 */
    Optional<DingTalkSettings> admin() {
        return store.find(IntegrationStore.DINGTALK).map(r -> new DingTalkSettings(r.text("clientId"), r.secret(),
                agentId(r.text("agentId"), "管理后台的 AgentId"), r.text("robotCode")));
    }

    /** 部署配置里的 */
    DingTalkSettings env() {
        return env;
    }
}
