package com.lingmao.scm.module.system.dto;

import java.util.List;

/**
 * 能切换到的一个测试账号（「切换账号」的列表）
 *
 * @param id       用户 id
 * @param username 登录名（以 SCM_TRIAL_SWITCH_PREFIX 开头）
 * @param nickname 名字
 * @param roles    角色名称，按角色的排序
 * @param current  是不是现在登录的这个
 */
public record TrialAccountVO(Long id, String username, String nickname, List<String> roles, boolean current) {
}
