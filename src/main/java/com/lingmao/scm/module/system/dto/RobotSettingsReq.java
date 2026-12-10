package com.lingmao.scm.module.system.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 改机器人设置（RFC 035 §3.6）。
 *
 * @param enabled        收不收私聊消息
 * @param cardTemplateId AI 卡片模板 ID（钉钉卡片平台里的模板 ID，以 .schema 结尾）；空着不用卡片、一整段 markdown 回
 */
public record RobotSettingsReq(@NotNull(message = "要说开还是关") Boolean enabled,
                               @Size(max = 100, message = "卡片模板 ID 最多 100 个字")
                               @Pattern(regexp = "^[A-Za-z0-9._-]*$", message = "卡片模板 ID 只有字母、数字、点、下划线、横线")
                               String cardTemplateId) {
}
