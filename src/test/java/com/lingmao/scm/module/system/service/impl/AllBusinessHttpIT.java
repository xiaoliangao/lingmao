package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.Rfc024HttpTestSupport;
import com.lingmao.scm.module.system.entity.SysMenu;
import com.lingmao.scm.module.system.mapper.SysMenuMapper;
import com.lingmao.scm.module.system.service.PermissionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AllBusinessHttpIT extends Rfc024HttpTestSupport {
    @Autowired PermissionService permissions;
    @Autowired SysMenuMapper menus;

    private long menu(long parent, String permission, boolean adminOnly, int type) {
        long id = jdbc.queryForObject("""
                INSERT INTO sys_menu(parent_id,name,type,perms,admin_only,path) VALUES (?,'测试权限',?,?,?,?) RETURNING id
                """, Long.class, parent, type, permission, adminOnly, "/rfc024-" + tag());
        cleanups.push(() -> jdbc.update("DELETE FROM sys_menu WHERE id=?", id));
        return id;
    }

    private List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>(); array.forEach(n -> values.add(n.stringValue())); return values;
    }

    @Test void migratedManagerGetsUnassignedFutureBusinessPermissionWithoutAdminIdentity() throws Exception {
        var manager = account(false);
        long managerRole = jdbc.queryForObject("SELECT id FROM sys_role WHERE code='manager' AND NOT deleted", Long.class);
        assertThat(jdbc.queryForObject("SELECT all_business FROM sys_role WHERE id=?", Boolean.class, managerRole)).isTrue();
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)", manager.id(), managerRole);
        String pagePerm = "rfc024:" + tag() + ":list", buttonPerm = "rfc024:" + tag() + ":audit", adminPerm = "rfc024:" + tag() + ":admin";
        long page = menu(0, pagePerm, false, 2);
        menu(page, buttonPerm, false, 3);
        long adminPage = menu(0, adminPerm, true, 2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sys_role_menu WHERE role_id=? AND menu_id=?", Integer.class, managerRole, page)).isZero();
        String access = login(manager, false).access();

        var me = get("/api/auth/me", access);
        assertThat(me.code()).isZero();
        assertThat(strings(me.data().path("perms"))).contains(buttonPerm, pagePerm, "data:all", "line:all").doesNotContain(adminPerm);
        List<String> adminPerms = jdbc.queryForList("SELECT perms FROM sys_menu WHERE admin_only AND perms IS NOT NULL AND perms<>'' AND NOT deleted", String.class);
        assertThat(permissions.loadPermissions(manager.id())).doesNotContainAnyElementsOf(adminPerms);
        assertThat(permissions.loadRoleCodes(manager.id())).contains("manager").doesNotContain("admin");
        assertThat(menus.selectMenusByUserId(manager.id()).stream().map(SysMenu::getId)).contains(page).doesNotContain(adminPage);
        assertThat(permissions.roleCanApprove(managerRole, buttonPerm)).isTrue();
        assertThat(get("/api/users", access).code()).isEqualTo(403);
        assertThat(get("/api/admin/backup-status", access).code()).isEqualTo(403);

        jdbc.update("UPDATE sys_menu SET status=0 WHERE id=?", page);
        assertThat(permissions.loadPermissions(manager.id())).doesNotContain(buttonPerm, pagePerm);
        assertThat(permissions.roleCanApprove(managerRole, buttonPerm)).isFalse();
    }

    @Test void roleSaveDetailListAndDisablingSwitchRestoreAssignedMenus() throws Exception {
        String admin = login(account(true), false).access();
        String code = "rfc024_" + tag(), granted = "rfc024:" + tag() + ":list", future = "rfc024:" + tag() + ":audit";
        long page = menu(0, granted, false, 2); menu(page, future, false, 3);
        var created = call("POST", "/api/roles", Map.of("code", code, "name", "测试管理层", "allBusiness", true), admin, null);
        assertThat(created.code()).isZero();
        long role = Long.parseLong(created.data().stringValue()); cleanups.push(() -> deleteRole(role));
        assertThat(get("/api/roles/" + role, admin).data().path("allBusiness").booleanValue()).isTrue();
        var list = get("/api/roles?code=" + code, admin);
        assertThat(list.code()).isZero();
        assertThat(list.data().path("list").get(0).path("allBusiness").booleanValue()).isTrue();
        assertThat(call("PUT", "/api/roles/" + role + "/menus", Map.of("ids", List.of(Long.toString(page))), admin, null).code()).isZero();
        var user = account(false); jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)", user.id(), role);
        assertThat(permissions.loadPermissions(user.id())).contains(granted, future, "data:all", "line:all");
        assertThat(permissions.roleCanApprove(role, future)).isTrue();

        jdbc.update("UPDATE sys_role SET status=0 WHERE id=?", role);
        assertThat(permissions.loadPermissions(user.id())).doesNotContain(future, "data:all", "line:all");
        assertThat(permissions.roleCanApprove(role, future)).isFalse();
        jdbc.update("UPDATE sys_role SET status=1 WHERE id=?", role);
        assertThat(call("PUT", "/api/roles/" + role, Map.of("code", code, "name", "测试管理层", "allBusiness", false), admin, null).code()).isZero();
        assertThat(get("/api/roles/" + role, admin).data().path("allBusiness").booleanValue()).isFalse();
        assertThat(permissions.loadPermissions(user.id())).contains(granted, "line:APPAREL").doesNotContain(future, "data:all", "line:all");
        assertThat(permissions.roleCanApprove(role, future)).isFalse();
        assertThat(get("/api/roles/" + role + "/menus", admin).data().get(0).stringValue()).isEqualTo(Long.toString(page));
    }
}
