package com.lingmao.scm.module.system.dto;

import java.util.List;

/**
 * 管理后台 › 消息推送 的"钉钉里是谁"（RFC 022 §3.1）：能收钉钉消息的账号（启用的内部账号）各对上了谁。
 *
 * @param directoryError 没取到钉钉通讯录的原因（没配钉钉、应用没开通讯录权限、连不上）；取到了是 null
 * @param memberCount    应用通讯录范围里有几个人；没取到是 null
 * @param newlyBound     "按名字对一遍"新对上了几个；只查看时是 null
 * @param rows           每个账号一行，没对上的在前
 */
public record DingTalkUsersVO(String directoryError, Integer memberCount, Integer newlyBound, List<DingTalkUserVO> rows) {
}
