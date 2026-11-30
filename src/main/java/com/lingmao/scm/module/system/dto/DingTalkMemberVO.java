package com.lingmao.scm.module.system.dto;

import java.util.List;

/**
 * 应用通讯录范围里的一个人，手动选的时候列出来（RFC 022 §3.1）。
 *
 * @param dingUserId 钉钉 userid
 * @param name       钉钉里的名字
 * @param depts      在哪几个部门（根部门不写），同名的靠它分
 * @param boundTo    已经对上的系统账号的名字（一个钉钉的人可以对几个账号）
 */
public record DingTalkMemberVO(String dingUserId, String name, List<String> depts, List<String> boundTo) {
}
