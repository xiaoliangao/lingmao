package com.lingmao.scm.module.system.service;

import com.lingmao.scm.module.system.dto.AuthTokens;
import com.lingmao.scm.module.system.dto.TrialAccountVO;
import com.lingmao.scm.module.system.entity.SysUser;
import com.lingmao.scm.security.LoginUser;

import java.util.List;

/**
 * 试用环境的「切换账号」：一个人测完整条流程要在业务、主管、理单、经理……之间来回换（自己建的单不能自己审），
 * 每次退出再输密码太慢。部署配置 {@code SCM_TRIAL_SWITCH_PREFIX}（如 {@code test_}）填了才开：
 * 登录名以它开头的是测试账号，超级管理员和测试账号能直接换成任何一个启用的测试账号，不用密码。
 * 正式环境不填，下面的接口一律 403，页面上也不出入口。
 */
public interface TrialAccountService {

    /** 这个人的页面上出不出「切换账号」：开着，而且他是超级管理员或者测试账号 */
    boolean canSwitch(SysUser user, List<String> roleCodes);

    /** 能切换到的测试账号（启用的），按建的先后。没开、或者调用的人不能切换，抛 403 */
    List<TrialAccountVO> list(LoginUser caller);

    /**
     * 换成这个测试账号：给它签一套新的登录（和登录一样），当前这张访问令牌作废；刷新会话由 Controller 按 Cookie 撤掉。
     * 没开、调用的人不能切换、目标不是测试账号抛 403；目标停用了、就是自己抛 1000
     */
    AuthTokens switchTo(LoginUser caller, Long targetId);
}
