package com.lingmao.scm.security;

import com.lingmao.scm.common.auth.CallerScope;
import com.lingmao.scm.module.system.service.PermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.function.Supplier;

/**
 * 以某个账号的身份跑一段（RFC 035）：钉钉机器人替本人审单、事务提交后按每个候选人的数据范围查"待我审核"时用。
 * 权限和 {@link JwtAuthFilter} 给浏览器登录的一样，每次从库里现取（收回权限马上生效）。
 * 停用、删除的，要先改初始密码的，工厂账号不让跑（抛 {@link Denied}）。跑完换回原来的身份
 */
@Component
@RequiredArgsConstructor
public class RunAs {

    private final PermissionService permissionService;

    /** 不能以这个账号的身份办事：message 是给本人看的一句话 */
    public static final class Denied extends RuntimeException {
        public Denied(String message) {
            super(message);
        }
    }

    public <T> T call(long userId, Supplier<T> work) {
        Set<String> perms = permissionService.loadPermissions(userId);
        if (perms == null) {
            throw new Denied("系统账号已停用或删除");
        }
        if (perms.contains(CallerScope.MUST_CHANGE_PASSWORD)) {
            throw new Denied("请先在系统里修改管理员给的初始密码");
        }
        if (CallerScope.factoryOf(perms) != null) {
            throw new Denied("工厂账号不能用");
        }
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser(userId, null), null,
                JwtAuthFilter.authorities(perms, null)));
        SecurityContextHolder.setContext(context);
        try {
            return work.get();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    public void run(long userId, Runnable work) {
        call(userId, () -> {
            work.run();
            return null;
        });
    }
}
