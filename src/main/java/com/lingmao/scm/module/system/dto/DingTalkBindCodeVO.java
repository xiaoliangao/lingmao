package com.lingmao.scm.module.system.dto;

import java.time.OffsetDateTime;

/**
 * 绑定钉钉的数字（RFC 035 §3.2）：在钉钉里发给机器人。
 *
 * @param code      6 位数字
 * @param expiresAt 到这个时间作废（10 分钟）
 */
public record DingTalkBindCodeVO(String code, OffsetDateTime expiresAt) {
}
