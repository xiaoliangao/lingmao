package com.lingmao.scm.module.system.dto;

import java.time.OffsetDateTime;

/**
 * 管理后台 › 消息推送：钉钉应用现在用的参数（RFC 022 §3）。Secret 不回原文，只回后 4 位。
 *
 * @param source           参数从哪来：ADMIN 管理后台填的 / ENV 部署配置（.env）里的 / NONE 都没有
 * @param clientId         应用的 Client ID（AppKey）
 * @param secretHint       Client Secret 的后 4 位，如 ****abcd；没填是 null
 * @param secretUnreadable 管理后台存的 Secret 解不开（换了服务器或 JWT_SECRET），要重填
 * @param agentId          填了发"工作通知"；空着用机器人单聊
 * @param robotCode        机器人单聊用的 robotCode；没单独填的是 Client ID
 * @param mode             ROBOT 机器人单聊 / WORK_NOTICE 工作通知
 * @param updateTime       管理后台上次保存的时间（source = ADMIN 才有）
 * @param updateByName     谁保存的
 * @param envConfigured    部署配置里也有一套（清掉管理后台的以后用它）
 */
public record DingTalkConfigVO(String source, String clientId, String secretHint, boolean secretUnreadable, String agentId,
                               String robotCode, String mode, OffsetDateTime updateTime, String updateByName, boolean envConfigured) {
}
