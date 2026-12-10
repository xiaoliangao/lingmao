package com.lingmao.scm.module.system.dto;

/**
 * 一个系统用户和钉钉里的人对上没有（RFC 022 §3.1）。
 *
 * @param userId     系统用户 id
 * @param username   登录账号
 * @param nickname   系统里的名字（按它和钉钉名字对）
 * @param dingUserId 对上的钉钉 userid；没对上是 null
 * @param dingName   对上时钉钉里的名字
 * @param bind       怎么对上的：NAME 按名字自动 / MANUAL 管理员手动选 / CONFIRMED 本人确认（RFC 035，机器人只认这种）；没对上是 null
 * @param state      BOUND 对上了 / GONE 对上的人不在应用通讯录范围里了（离职、调出范围） / READY 能按名字对上，下次发消息或点"按名字对一遍"时记下 /
 *                   NONE 钉钉里没有同名的 / MANY 钉钉里有几个同名的 / SAME_NAME 系统里有几个账号同名 / UNKNOWN 没取到钉钉通讯录（看 directoryError）
 * @param candidates 钉钉里同名的有几个
 */
public record DingTalkUserVO(Long userId, String username, String nickname, String dingUserId, String dingName, String bind,
                             String state, int candidates) {
}
