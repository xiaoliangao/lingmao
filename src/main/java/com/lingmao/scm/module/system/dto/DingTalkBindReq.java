package com.lingmao.scm.module.system.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 手动给一个系统用户选钉钉里的人（RFC 022 §3.1）。
 *
 * @param dingUserId 钉钉里那个人的 userid，从 {@code GET /api/admin/notify/dingtalk/members} 里选
 */
public record DingTalkBindReq(
        @NotBlank(message = "选钉钉里的人") @Size(max = 64, message = "钉钉 userid 最长 64 个字") String dingUserId) {
}
