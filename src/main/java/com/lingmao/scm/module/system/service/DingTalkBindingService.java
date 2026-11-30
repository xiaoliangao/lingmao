package com.lingmao.scm.module.system.service;

import com.lingmao.scm.module.system.dto.DingTalkMemberVO;
import com.lingmao.scm.module.system.dto.DingTalkUsersVO;

import java.util.List;

/**
 * 系统用户和钉钉里的人怎么对上（RFC 022 §3.1，用户 11-30：按名字，不按手机号）。
 * 发消息时没对上的人自动按名字对；对不上的管理员手动选。只给超级管理员（货期预警的 {@link #matchQuietly()} 除外）
 */
public interface DingTalkBindingService {

    /** 每个能收消息的账号对上了谁；钉钉通讯录取不到时照样列，原因在 directoryError */
    DingTalkUsersVO users();

    /** 还没对上的按名字对一遍（拉最新的通讯录）；钉钉没配、报错的回 1000 */
    DingTalkUsersVO matchByName();

    /** 应用通讯录范围里的人，手动选用；钉钉没配、报错的回 1000 */
    List<DingTalkMemberVO> members();

    /** 手动选：dingUserId 要在应用通讯录范围里 */
    void bind(long userId, String dingUserId);

    /** 解除；下次发消息时又会按名字对 */
    void unbind(long userId);

    /** 每天货期预警前对一遍；钉钉没配、报错的只记日志 */
    void matchQuietly();
}
