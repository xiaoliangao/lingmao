package com.lingmao.scm.module.system.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 保存钉钉应用的参数（RFC 022 §3）：保存前拿 Client ID、Secret 去钉钉取一次 token，钉钉不认的不存。
 *
 * @param clientId     应用的 Client ID（钉钉开发者后台 › 应用 › 凭证与基础信息；旧叫法 AppKey）
 * @param clientSecret 应用的 Client Secret（AppSecret）；空着是不改，用上次存的
 * @param agentId      应用的 AgentId：填了发"工作通知"，空着用应用的机器人单聊发
 * @param robotCode    机器人的 robotCode：空着取 Client ID（应用自带的机器人就是这个）
 */
public record DingTalkConfigReq(
        @NotBlank(message = "填 Client ID") @Size(max = 64, message = "Client ID 最长 64 个字") String clientId,
        @Size(max = 128, message = "Client Secret 最长 128 个字") String clientSecret,
        @Pattern(regexp = "\\d{1,19}", message = "AgentId 是一串数字") String agentId,
        @Size(max = 64, message = "robotCode 最长 64 个字") String robotCode) {
}
