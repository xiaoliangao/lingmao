package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.auth.CallerScope;
import com.lingmao.scm.module.system.dto.MenuVO;
import com.lingmao.scm.module.system.entity.RoleDataScope;
import com.lingmao.scm.module.system.entity.SysUser;
import com.lingmao.scm.module.system.mapper.SysMenuMapper;
import com.lingmao.scm.module.system.mapper.SysRoleMapper;
import com.lingmao.scm.module.system.mapper.SysUserMapper;
import com.lingmao.scm.module.system.service.PermissionService;
import com.lingmao.scm.security.LineScope;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class PermissionServiceImpl implements PermissionService {

    private final SysUserMapper sysUserMapper;
    private final SysRoleMapper sysRoleMapper;
    private final SysMenuMapper sysMenuMapper;

    @Override
    public Set<String> loadPermissions(Long userId) {
        SysUser user = sysUserMapper.selectById(userId);
        if (user == null || user.getStatus() != 1) {
            return null;
        }
        // 管理员给的密码还没改：一个业务权限都不给，只有这个标识（RFC 018 §2）
        if (Boolean.TRUE.equals(user.getPwdMustChange())) {
            return Set.of(CallerScope.MUST_CHANGE_PASSWORD);
        }
        // 工厂账号（RFC 019 §7）：不看角色（也分不了角色），只有这一个标识，能调哪些接口由 @FactoryAccess 定
        if (user.getPartnerId() != null) {
            return Set.of(CallerScope.factory(user.getPartnerId()));
        }
        Set<String> perms = new LinkedHashSet<>(sysMenuMapper.selectPermsByUserId(userId));
        // 数据范围是"全部"的多给一个 data:all（RFC 001 §8）：过滤器每个请求都调这里，以后查单据时看权限就知道，不用另外查库。
        // 品类线同理：超级管理员、全部业务权限角色 line:all，别人每条线一个 line:XXX
        SysRoleMapper.ScopeFlags flags = sysRoleMapper.selectScopeFlags(userId);
        if (flags != null && flags.allData()) {
            perms.add(RoleDataScope.ALL_AUTHORITY);
        }
        // 审核不受数据范围限制（V49）：同理多给一个 data:audit-any，DataScope.orAuditing 看它
        if (flags != null && flags.auditAny()) {
            perms.add(RoleDataScope.AUDIT_ANY_AUTHORITY);
        }
        if (flags != null && flags.allLines()) {
            perms.add(LineScope.ALL_AUTHORITY);
        } else if (user.getProductLines() != null) {
            perms.addAll(LineScope.authorities(user.getProductLines()));
        }
        return perms;
    }

    @Override
    public List<String> loadRoleCodes(Long userId) {
        return sysRoleMapper.selectCodesByUserId(userId);
    }

    @Override
    public List<Long> loadRoleIds(Long userId) {
        return sysRoleMapper.selectIdsByUserId(userId);
    }

    @Override
    public List<Long> userIdsWithPermission(String permission) {
        return sysMenuMapper.selectUserIdsByPerm(permission);
    }

    @Override
    public List<Long> userIdsInRole(Long roleId) {
        return sysRoleMapper.selectUserIdsByRole(roleId);
    }

    @Override
    public boolean roleCanApprove(Long roleId, String permission) {
        return sysMenuMapper.roleCanApprove(roleId, permission);
    }

    @Override
    public List<MenuVO> loadMenuTree(Long userId) {
        return MenuVO.tree(sysMenuMapper.selectMenusByUserId(userId));
    }
}
