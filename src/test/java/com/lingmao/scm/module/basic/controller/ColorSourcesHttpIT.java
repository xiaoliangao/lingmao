package com.lingmao.scm.module.basic.controller;

import com.lingmao.scm.Rfc024HttpTestSupport;
import com.lingmao.scm.TestColors;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ColorSourcesHttpIT extends Rfc024HttpTestSupport {
    private long create(String access, String name) throws Exception {
        String code = null;
        for (char first = 'A'; first <= 'Z' && code == null; first++) {
            for (char second = 'A'; second <= 'Z'; second++) {
                String candidate = "" + first + second;
                if (jdbc.queryForObject("SELECT count(*) FROM bas_color WHERE code=?", Integer.class, candidate) == 0) {
                    code = candidate;
                    break;
                }
            }
        }
        assertThat(code).as("unused two-letter color code").isNotNull();
        var reply = call("POST", "/api/colors", Map.of("code", code, "name", name), access, null);
        assertThat(reply.code()).isZero();
        long id = Long.parseLong(reply.data().stringValue());
        cleanups.push(() -> jdbc.update("DELETE FROM bas_color WHERE id=?", id));
        return id;
    }

    private JsonNode item(Reply reply, long id) {
        assertThat(reply.code()).isZero();
        for (var row : reply.data().path("list")) {
            if (Long.toString(id).equals(row.path("id").stringValue())) return row;
        }
        throw new AssertionError("颜色未返回: " + id);
    }

    @Test void basicsAndColorSelectCreationRecordCurrentUserAndReturnCreatorTime() throws Exception {
        var creator = account(true);
        String nickname = "颜色添加人" + tag();
        jdbc.update("UPDATE sys_user SET nickname=? WHERE id=?", nickname, creator.id());
        String access = login(creator, false).access();
        String keyword = tag();
        // 资料页与 ColorSelect 都使用 POST /api/colors。
        long basics = create(access, "资料页" + keyword);
        long inline = create(access, "选色新增" + keyword);
        var page = get("/api/colors?keyword=" + keyword, access);
        assertThat(page.data().path("total").intValue()).isEqualTo(2);
        for (long id : List.of(basics, inline)) {
            assertThat(jdbc.queryForObject("SELECT create_by FROM bas_color WHERE id=?", Long.class, id)).isEqualTo(creator.id());
            JsonNode row = item(page, id);
            assertThat(row.path("createByName").stringValue()).isEqualTo(nickname);
            OffsetDateTime stored = jdbc.queryForObject("SELECT create_time FROM bas_color WHERE id=?", OffsetDateTime.class, id);
            assertThat(OffsetDateTime.parse(row.path("createTime").stringValue()).toInstant())
                    .isEqualTo(stored.toInstant().truncatedTo(ChronoUnit.SECONDS));
        }
        assertThat(get("/api/colors/options", access).code()).isZero();
        assertThat(get("/api/colors/recent", access).code()).isZero();
    }

    @Test void systemCreatorIsNullAndDisabledOrDeletedCreatorKeepsNickname() throws Exception {
        var creator = account(true);
        String nickname = "历史添加人" + tag();
        jdbc.update("UPDATE sys_user SET nickname=? WHERE id=?", nickname, creator.id());
        String creatorAccess = login(creator, false).access();
        String readerAccess = login(account(true), false).access();
        String keyword = tag();
        long userColor = create(creatorAccess, "用户颜色" + keyword);
        long systemColor = TestColors.insert(jdbc, "系统颜色" + keyword);
        cleanups.push(() -> jdbc.update("DELETE FROM bas_color WHERE id=?", systemColor));

        var page = get("/api/colors?keyword=" + keyword, readerAccess);
        assertThat(item(page, systemColor).has("createByName")).isTrue();
        assertThat(item(page, systemColor).path("createByName").isNull()).isTrue();
        assertThat(item(page, systemColor).path("createTime").stringValue()).isNotBlank();
        jdbc.update("UPDATE sys_user SET status=0 WHERE id=?", creator.id());
        assertThat(item(get("/api/colors?keyword=" + keyword, readerAccess), userColor).path("createByName").stringValue())
                .isEqualTo(nickname);
        jdbc.update("UPDATE sys_user SET deleted=true WHERE id=?", creator.id());
        assertThat(item(get("/api/colors?keyword=" + keyword, readerAccess), userColor).path("createByName").stringValue())
                .isEqualTo(nickname);
    }
}
