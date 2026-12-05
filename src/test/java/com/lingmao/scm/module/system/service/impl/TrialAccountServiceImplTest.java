package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.system.dto.AuthTokens;
import com.lingmao.scm.module.system.dto.TrialAccountVO;
import com.lingmao.scm.module.system.entity.SysUser;
import com.lingmao.scm.module.system.mapper.SysUserMapper;
import com.lingmao.scm.module.system.mapper.SysUserRoleMapper;
import com.lingmao.scm.module.system.mapper.SysUserRoleMapper.UserRoleName;
import com.lingmao.scm.module.system.service.PermissionService;
import com.lingmao.scm.security.JwtUtil;
import com.lingmao.scm.security.LoginSessionStore;
import com.lingmao.scm.security.LoginUser;
import com.lingmao.scm.security.RefreshSessionService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TrialAccountServiceImplTest {

    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private SysUserRoleMapper sysUserRoleMapper;
    @Mock
    private PermissionService permissionService;
    @Mock
    private JwtUtil jwtUtil;
    @Mock
    private LoginSessionStore loginSessionStore;
    @Mock
    private RefreshSessionService refreshSessions;

    private TrialAccountServiceImpl service(String prefix) {
        return new TrialAccountServiceImpl(sysUserMapper, sysUserRoleMapper, permissionService, jwtUtil,
                loginSessionStore, refreshSessions, prefix);
    }

    private static SysUser user(long id, String username) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(username);
        u.setNickname(username);
        u.setPassword("hash-" + id);
        u.setStatus(1);
        return u;
    }

    /** 规则：部署配置没填开头（正式环境）就没开：谁都不出入口，接口 403，连库都不查 */
    @Test
    void notConfigured_noEntryAnd403() {
        TrialAccountServiceImpl off = service("  ");

        assertThat(off.canSwitch(user(1, "admin"), List.of("admin"))).isFalse();
        assertThatThrownBy(() -> off.list(new LoginUser(1L, "jti-1")))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(403);
        verify(sysUserMapper, never()).selectById(anyLong());
    }

    /** 规则：开了以后，超级管理员和测试账号能切换；别的正式账号不能（入口不出，接口 403） */
    @Test
    void onlyAdminAndTrialAccountsCanSwitch() {
        TrialAccountServiceImpl on = service("test_");

        assertThat(on.canSwitch(user(1, "admin"), List.of("admin"))).isTrue();
        assertThat(on.canSwitch(user(2, "test_sales"), List.of("sales"))).isTrue();
        assertThat(on.canSwitch(user(3, "zhangsan"), List.of("sales_lead"))).isFalse();
        // _ 不是通配符：testXsales 不是测试账号
        assertThat(on.canSwitch(user(4, "testxsales"), List.of("sales"))).isFalse();

        when(sysUserMapper.selectById(3L)).thenReturn(user(3, "zhangsan"));
        when(permissionService.loadRoleCodes(3L)).thenReturn(List.of("sales_lead"));
        assertThatThrownBy(() -> on.switchTo(new LoginUser(3L, "jti-3"), 2L))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(403);
        verify(loginSessionStore, never()).save(anyString(), anyLong(), anyString());
    }

    /** 规则：只能换成测试账号——超级管理员、正式账号不在可换的范围里，测试账号不能借此登上管理员 */
    @Test
    void switchTo_nonTrialTarget_403() {
        TrialAccountServiceImpl on = service("test_");
        when(sysUserMapper.selectById(2L)).thenReturn(user(2, "test_sales"));
        when(permissionService.loadRoleCodes(2L)).thenReturn(List.of("sales"));
        when(sysUserMapper.selectById(1L)).thenReturn(user(1, "admin"));

        assertThatThrownBy(() -> on.switchTo(new LoginUser(2L, "jti-2"), 1L))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(403);
        verify(refreshSessions, never()).issue(any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    /** 规则：换成功 = 给目标签一套新登录（和登录一样先登记会话再开刷新会话），旧的访问令牌作废 */
    @Test
    void switchTo_ok_issuesTargetSessionAndDropsOld() {
        TrialAccountServiceImpl on = service("test_");
        when(sysUserMapper.selectById(1L)).thenReturn(user(1, "admin"));
        when(permissionService.loadRoleCodes(1L)).thenReturn(List.of("admin"));
        when(sysUserMapper.selectById(5L)).thenReturn(user(5, "test_sales_lead"));
        when(jwtUtil.createToken(eq(5L), anyString())).thenReturn("access-5");
        AuthTokens tokens = new AuthTokens("access-5", "refresh-5", "browser-5", 3600);
        when(refreshSessions.issue("access-5", false)).thenReturn(tokens);

        assertThat(on.switchTo(new LoginUser(1L, "jti-admin"), 5L)).isEqualTo(tokens);

        verify(loginSessionStore).save(anyString(), eq(5L), eq("hash-5"));
        verify(loginSessionStore).remove("jti-admin");
    }

    @Test
    void switchTo_inheritsPersistentFamily() {
        TrialAccountServiceImpl on = service("test_");
        when(sysUserMapper.selectById(1L)).thenReturn(user(1, "admin"));
        when(permissionService.loadRoleCodes(1L)).thenReturn(List.of("admin"));
        when(sysUserMapper.selectById(5L)).thenReturn(user(5, "test_sales"));
        when(jwtUtil.createToken(eq(5L), anyString())).thenReturn("access-5");
        when(refreshSessions.isPersistent("jti-admin")).thenReturn(true);

        on.switchTo(new LoginUser(1L, "jti-admin"), 5L);

        verify(refreshSessions).issue("access-5", true);
    }

    /** 规则：列表只列测试账号、带角色名，标出现在是哪个 */
    @Test
    void list_marksCurrentAndRoles() {
        TrialAccountServiceImpl on = service("test_");
        when(sysUserMapper.selectById(2L)).thenReturn(user(2, "test_sales"));
        when(permissionService.loadRoleCodes(2L)).thenReturn(List.of("sales"));
        when(sysUserMapper.selectList(any())).thenReturn(List.of(user(2, "test_sales"), user(3, "testxlead"), user(5, "test_sales_lead")));
        when(sysUserRoleMapper.selectRoleNames(List.of(2L, 5L)))
                .thenReturn(List.of(new UserRoleName(2L, 10L, "业务"), new UserRoleName(5L, 11L, "业务主管")));

        List<TrialAccountVO> list = on.list(new LoginUser(2L, "jti-2"));

        assertThat(list).extracting(TrialAccountVO::username).containsExactly("test_sales", "test_sales_lead");
        assertThat(list.get(0).current()).isTrue();
        assertThat(list.get(1).roles()).containsExactly("业务主管");
    }
}
