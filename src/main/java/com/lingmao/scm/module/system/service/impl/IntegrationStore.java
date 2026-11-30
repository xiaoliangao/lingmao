package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.secret.SecretBox;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * sys_integration 的读写（RFC 022 §2）：一种外部服务一行，参数放 settings（JSON），密钥加密放 secret。
 * 密钥只在这里加密、解密：读出来的 {@link Row#secret()} 已经是明文；解不开（换了 JWT_SECRET）是 null、{@link Row#unreadable()} 为 true
 */
@Component
@RequiredArgsConstructor
class IntegrationStore {

    static final String DINGTALK = "DINGTALK";
    /** AI 功能用的模型服务：助手和对账单识别共用（V75 前叫 OCR） */
    static final String AI = "AI";

    private final JdbcTemplate jdbc;
    private final SecretBox box;
    private final JsonMapper json;

    /**
     * 库里的一行
     *
     * @param secret     解出来的密钥；没存或解不开是 null
     * @param unreadable 存了密钥、但解不开
     */
    record Row(JsonNode settings, String secret, boolean unreadable, String secretHint, Long updateBy, OffsetDateTime updateTime) {

        String text(String field) {
            String v = settings.path(field).asString("");
            return v.isBlank() ? null : v;
        }
    }

    Optional<Row> find(String code) {
        List<Row> rows = jdbc.query("SELECT settings::text, secret, secret_hint, update_by, update_time FROM sys_integration WHERE code = ?",
                (rs, n) -> {
                    String sealed = rs.getString(2);
                    String plain = sealed == null ? null : box.open(sealed).orElse(null);
                    long by = rs.getLong(4);
                    return new Row(json.readTree(rs.getString(1)), plain, sealed != null && plain == null, rs.getString(3),
                            rs.wasNull() ? null : by, rs.getObject(5, OffsetDateTime.class));
                }, code);
        return rows.stream().findFirst();
    }

    /** 整行覆盖；secret 是明文，这里加密 */
    void save(String code, Map<String, ?> settings, String secret, Long userId) {
        jdbc.update("""
                INSERT INTO sys_integration (code, settings, secret, secret_hint, update_by, update_time)
                VALUES (?, ?::jsonb, ?, ?, ?, now())
                ON CONFLICT (code) DO UPDATE SET settings = EXCLUDED.settings, secret = EXCLUDED.secret,
                    secret_hint = EXCLUDED.secret_hint, update_by = EXCLUDED.update_by, update_time = now()
                """, code, json.writeValueAsString(settings), box.seal(secret), SecretBox.hint(secret), userId);
    }

    void delete(String code) {
        jdbc.update("DELETE FROM sys_integration WHERE code = ?", code);
    }
}
