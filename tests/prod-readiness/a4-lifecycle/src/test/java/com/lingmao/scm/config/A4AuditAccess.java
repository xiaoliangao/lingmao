package com.lingmao.scm.config;

import org.springframework.test.context.jdbc.Sql;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** 预置审计按钮继承管理后台权限。另建临时业务按钮，让只分到某一类字段权限的测试账号也能查审计。 */
@Retention(RetentionPolicy.RUNTIME)
@Sql(statements = """
        INSERT INTO sys_menu(parent_id,name,type,perms,visible,admin_only)
        VALUES (0,'A4字段审计测试',3,'system:audit:query',false,false);
        """)
@Sql(executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD, statements = {
        "DELETE FROM sys_role_menu WHERE menu_id IN (SELECT id FROM sys_menu WHERE name='A4字段审计测试' AND perms='system:audit:query')",
        "DELETE FROM sys_menu WHERE name='A4字段审计测试' AND perms='system:audit:query'"
})
public @interface A4AuditAccess {
}
