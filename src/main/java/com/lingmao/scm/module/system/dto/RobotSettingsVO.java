package com.lingmao.scm.module.system.dto;

import java.time.OffsetDateTime;

/**
 * 管理后台 › 消息推送 › 机器人（RFC 035 §3.6）。
 *
 * @param enabled        收不收私聊消息（Stream 模式）
 * @param cardTemplateId 问数用的 AI 卡片模板 ID；空着用一整段 markdown 回
 * @param configured     钉钉的 Client ID、Secret 配好了
 * @param state          连接：OFF 没开 / CONNECTING 在连 / CONNECTED 连上了 / ERROR 没连上（看 error，会自己重试）
 * @param error          没连上的原因
 * @param since          进入这个状态的时间
 * @param lastMessageAt  最近收到一条私聊消息的时间
 * @param confirmedCount 本人确认绑定了几个账号
 */
public record RobotSettingsVO(boolean enabled, String cardTemplateId, boolean configured, String state, String error,
                              OffsetDateTime since, OffsetDateTime lastMessageAt, long confirmedCount) {
}
