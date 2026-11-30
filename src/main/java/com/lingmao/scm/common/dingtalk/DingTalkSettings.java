package com.lingmao.scm.common.dingtalk;

/**
 * 钉钉应用的参数（RFC 022 §3）。从哪来由 {@link DingTalkSettingsSource} 定：管理后台填的优先，没填用部署配置。
 *
 * @param clientId     应用的 Client ID（旧叫法 AppKey）
 * @param clientSecret 应用的 Client Secret（AppSecret）
 * @param agentId      填了发"工作通知"（应用的 AgentId）；空着用机器人单聊发
 * @param robotCode    机器人单聊用的 robotCode；空着取 clientId（钉钉里应用自带的机器人就是这个）
 */
public record DingTalkSettings(String clientId, String clientSecret, Long agentId, String robotCode) {

    public DingTalkSettings {
        clientId = clientId == null ? "" : clientId.strip();
        clientSecret = clientSecret == null ? "" : clientSecret.strip();
        robotCode = robotCode == null || robotCode.isBlank() ? clientId : robotCode.strip();
    }

    /** Client ID、Client Secret 都有才算配好 */
    public boolean usable() {
        return !clientId.isEmpty() && !clientSecret.isEmpty();
    }

    @Override
    public String toString() {
        return "DingTalkSettings[clientId=" + clientId + ", agentId=" + agentId + ", robotCode=" + robotCode + "]";   // 不把 Secret 打进日志
    }

    /** 发工作通知（填了 AgentId）还是机器人单聊 */
    public boolean workNotice() {
        return agentId != null;
    }
}
