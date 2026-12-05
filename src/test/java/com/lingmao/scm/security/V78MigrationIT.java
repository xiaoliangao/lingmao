package com.lingmao.scm.security;

import com.lingmao.scm.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import javax.sql.DataSource;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
class V78MigrationIT {
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;

    @Test void upgradePreservesOldExpiryAndDefaultsAndOnlyEnablesEligibleManager() throws Exception {
        assertThat(jdbc.queryForObject("SELECT success FROM flyway_schema_history WHERE version='78'", Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM sys_menu WHERE parent_id=0 AND type=1 AND path='/fg' AND NOT deleted", Integer.class)).isZero();
        // 隔离 schema 模拟 V77 的旧列与数据，直接执行这次实际迁移；最后回滚全部 DDL。
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var sql = connection.createStatement()) {
                String schema = "v78_" + UUID.randomUUID().toString().replace("-", "");
                sql.execute("CREATE SCHEMA " + schema);
                sql.execute("SET LOCAL search_path TO " + schema);
                sql.execute("CREATE TABLE sys_refresh_session(expires_at timestamptz NOT NULL)");
                sql.execute("INSERT INTO sys_refresh_session VALUES ('2026-12-11T12:00:00Z')");
                sql.execute("CREATE TABLE sys_role(code text NOT NULL, deleted boolean NOT NULL)");
                sql.execute("INSERT INTO sys_role VALUES ('manager',false),('manager',true),('other',false)");
                sql.execute("CREATE TABLE sys_menu(parent_id bigint, type int, path text, status int, deleted boolean)");
                sql.execute("INSERT INTO sys_menu VALUES (0,1,'/fg',1,false),(0,1,'/other',1,false),(1,2,'/fg',1,false)");
                ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/V78__remember_login_and_all_business.sql"));
                try (var rows = sql.executeQuery("SELECT persistent, expires_at='2026-12-11T12:00:00Z'::timestamptz AS same_expiry FROM sys_refresh_session")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getBoolean("persistent")).isTrue();
                    assertThat(rows.getBoolean("same_expiry")).isTrue();
                }
                try (var rows = sql.executeQuery("SELECT count(*) FROM sys_role WHERE all_business AND code='manager' AND NOT deleted")) {
                    rows.next(); assertThat(rows.getInt(1)).isEqualTo(1);
                }
                try (var rows = sql.executeQuery("SELECT count(*) FROM sys_role WHERE all_business")) {
                    rows.next(); assertThat(rows.getInt(1)).isEqualTo(1);
                }
                try (var rows = sql.executeQuery("SELECT count(*) FROM sys_menu WHERE status=0 AND parent_id=0 AND type=1 AND path='/fg'")) {
                    rows.next(); assertThat(rows.getInt(1)).isEqualTo(1);
                }
                try (var rows = sql.executeQuery("SELECT count(*) FROM sys_menu WHERE status=1")) {
                    rows.next(); assertThat(rows.getInt(1)).isEqualTo(2);
                }
            } finally {
                connection.rollback();
            }
        }
    }
}
