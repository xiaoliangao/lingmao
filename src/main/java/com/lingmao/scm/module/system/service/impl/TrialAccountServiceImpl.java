package com.lingmao.scm.module.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.system.dto.AuthTokens;
import com.lingmao.scm.module.system.dto.TrialAccountVO;
import com.lingmao.scm.module.system.entity.SysRole;
import com.lingmao.scm.module.system.entity.SysUser;
import com.lingmao.scm.module.system.mapper.SysUserMapper;
import com.lingmao.scm.module.system.mapper.SysUserRoleMapper;
import com.lingmao.scm.module.system.service.PermissionService;
import com.lingmao.scm.module.system.service.TrialAccountService;
import com.lingmao.scm.security.JwtUtil;
import com.lingmao.scm.security.LoginSessionStore;
import com.lingmao.scm.security.LoginUser;
import com.lingmao.scm.security.RefreshSessionService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class TrialAccountServiceImpl implements TrialAccountService {

    private final SysUserMapper sysUserMapper;
    private final SysUserRoleMapper sysUserRoleMapper;
    private final PermissionService permissionService;
    private final JwtUtil jwtUtil;
    private final LoginSessionStore loginSessionStore;
    private final RefreshSessionService refreshSessions;
    /** 测试账号登录名的开头，小写；空的是没开 */
    private final String prefix;

    public TrialAccountServiceImpl(SysUserMapper sysUserMapper, SysUserRoleMapper sysUserRoleMapper,
                                   PermissionService permissionService, JwtUtil jwtUtil,
                                   LoginSessionStore loginSessionStore, RefreshSessionService refreshSessions,
                                   @Value("${scm.trial.switch-prefix:}") String prefix) {
        this.sysUserMapper = sysUserMapper;
        this.sysUserRoleMapper = sysUserRoleMapper;
        this.permissionService = permissionService;
        this.jwtUtil = jwtUtil;
        this.loginSessionStore = loginSessionStore;
        this.refreshSessions = refreshSessions;
        this.prefix = prefix == null ? "" : prefix.trim().toLowerCase(Locale.ROOT);
    }

    private boolean enabled() {
        return !prefix.isEmpty();
    }

    private boolean isTrial(SysUser user) {
        return enabled() && user.getUsername() != null && user.getUsername().startsWith(prefix);
    }

    @Override
    public boolean canSwitch(SysUser user, List<String> roleCodes) {
        return enabled() && (isTrial(user) || roleCodes.contains(SysRole.ADMIN_CODE));
    }

    /** 调用的人：没开、助手令牌、不是超级管理员也不是测试账号，一律 403 */
    private SysUser caller(LoginUser caller) {
        if (!enabled()) {
            throw new BizException(403, "这套系统没开切换账号（只在试用环境开）");
        }
        if (caller == null || caller.assistant()) {
            throw new BizException(403, "不能切换账号");
        }
        SysUser me = sysUserMapper.selectById(caller.userId());
        if (me == null || !canSwitch(me, permissionService.loadRoleCodes(me.getId()))) {
            throw new BizException(403, "只有超级管理员和测试账号能切换账号");
        }
        return me;
    }

    @Override
    public List<TrialAccountVO> list(LoginUser caller) {
        SysUser me = caller(caller);
        // likeRight 里的 _ 是通配符，查出来再按开头筛一遍
        List<SysUser> users = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .likeRight(SysUser::getUsername, prefix)
                        .eq(SysUser::getStatus, 1)
                        .orderByAsc(SysUser::getId))
                .stream().filter(this::isTrial).toList();
        if (users.isEmpty()) {
            return List.of();
        }
        Map<Long, List<String>> roles = sysUserRoleMapper.selectRoleNames(users.stream().map(SysUser::getId).toList()).stream()
                .collect(Collectors.groupingBy(SysUserRoleMapper.UserRoleName::userId, LinkedHashMap::new,
                        Collectors.mapping(SysUserRoleMapper.UserRoleName::roleName, Collectors.toList())));
        return users.stream()
                .map(u -> new TrialAccountVO(u.getId(), u.getUsername(), u.getNickname(),
                        roles.getOrDefault(u.getId(), List.of()), u.getId().equals(me.getId())))
                .toList();
    }

    @Override
    @Transactional
    public AuthTokens switchTo(LoginUser caller, Long targetId) {
        SysUser me = caller(caller);
        SysUser target = sysUserMapper.selectById(targetId);
        if (target == null || !isTrial(target)) {
            throw new BizException(403, "只能切换到测试账号（登录名以 " + prefix + " 开头的）");
        }
        if (target.getStatus() == null || target.getStatus() != 1) {
            throw new BizException("这个账号停用了");
        }
        if (target.getId().equals(me.getId())) {
            throw new BizException("现在登录的就是这个账号");
        }
        // 和登录一样签：先登记会话（带着当前的密码哈希，同时有人改了密码就签不出来），再开刷新会话
        String jti = UUID.randomUUID().toString();
        loginSessionStore.save(jti, target.getId(), target.getPassword());
        AuthTokens tokens = refreshSessions.issue(jwtUtil.createToken(target.getId(), jti),
                refreshSessions.isPersistent(caller.jti()));
        loginSessionStore.remove(caller.jti());
        return tokens;
    }
}
