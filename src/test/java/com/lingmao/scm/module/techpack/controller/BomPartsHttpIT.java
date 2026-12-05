package com.lingmao.scm.module.techpack.controller;

import com.lingmao.scm.Rfc024HttpTestSupport;
import com.lingmao.scm.module.system.cache.DictCache;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class BomPartsHttpIT extends Rfc024HttpTestSupport {
    @Autowired DictCache cache;

    private void cleanupValue(String value) {
        cleanups.push(() -> {
            jdbc.update("DELETE FROM sys_dict_data WHERE type_code='bom_part' AND value=?", value);
            cache.evictAfterCommit("bom_part");
        });
    }

    private String create(String access, String label, Integer sort) throws Exception {
        var body = new java.util.LinkedHashMap<String, Object>(); body.put("label", label);
        if (sort != null) body.put("sort", sort);
        var reply = call("POST", "/api/bom-parts", body, access, null);
        assertThat(reply.code()).isZero();
        String value = reply.data().path("value").stringValue(); cleanupValue(value);
        assertThat(reply.data().path("label").stringValue()).isEqualTo(label.strip());
        return value;
    }

    private JsonNode item(Reply reply, String value) {
        assertThat(reply.code()).isZero();
        for (var item : reply.data()) if (value.equals(item.path("value").stringValue())) return item;
        throw new AssertionError("部位未返回: " + value);
    }

    @Test void crudSortDuplicateNamesAndImmediateDictionaryCacheInvalidation() throws Exception {
        String access = login(account(true), false).access();
        String label = "部位" + tag();
        int maxSort = jdbc.queryForObject("SELECT coalesce(max(sort),0) FROM sys_dict_data WHERE type_code='bom_part' AND NOT deleted", Integer.class);
        String value = create(access, " " + label + " ", null);
        assertThat(item(get("/api/bom-parts", access), value).path("sort").intValue()).isEqualTo(maxSort + 1);
        assertThat(item(get("/api/dict-data/by-type/bom_part", access), value).path("label").stringValue()).isEqualTo(label);

        String renamed = "改名" + tag();
        assertThat(call("PUT", "/api/bom-parts/" + value, Map.of("label", " " + renamed + " ", "sort", -2000), access, null).code()).isZero();
        assertThat(item(get("/api/dict-data/by-type/bom_part", access), value).path("label").stringValue()).isEqualTo(renamed);
        String second = create(access, "另一个" + tag(), -2000);
        var all = get("/api/bom-parts", access);
        List<JsonNode> rows = new ArrayList<>(); all.data().forEach(rows::add);
        assertThat(rows).isSortedAccordingTo(Comparator.comparingInt((JsonNode n) -> n.path("sort").intValue())
                .thenComparing(n -> n.path("value").stringValue()));
        assertThat(call("PUT", "/api/bom-parts/" + second, Map.of("label", renamed, "sort", 3), access, null).code()).isEqualTo(1000);

        assertThat(call("POST", "/api/bom-parts/" + value + "/disable", Map.of(), access, null).code()).isZero();
        assertThat(item(get("/api/bom-parts", access), value).path("status").intValue()).isZero();
        assertThat(item(get("/api/dict-data/by-type/bom_part", access), value).path("status").intValue()).isZero();
        var duplicate = call("POST", "/api/bom-parts", Map.of("label", " " + renamed + " "), access, null);
        assertThat(duplicate.code()).isEqualTo(1000);
        assertThat(duplicate.body().path("msg").stringValue()).isEqualTo("部位「" + renamed + "」已经有了");

        var inline = call("POST", "/api/tech-packs/bom-parts", Map.of("label", renamed), access, null);
        assertThat(inline.code()).isZero();
        assertThat(inline.data().path("value").stringValue()).isEqualTo(value);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sys_dict_data WHERE type_code='bom_part' AND label=? AND NOT deleted", Integer.class, renamed)).isEqualTo(1);
        assertThat(call("POST", "/api/bom-parts/" + value + "/enable", Map.of(), access, null).code()).isZero();
        assertThat(item(get("/api/dict-data/by-type/bom_part", access), value).path("status").intValue()).isEqualTo(1);

        String builtin = "BUILT_" + tag();
        jdbc.update("INSERT INTO sys_dict_data(type_code,value,label,builtin) VALUES ('bom_part',?,?,true)", builtin, "内置" + tag());
        cleanupValue(builtin);
        assertThat(call("PUT", "/api/bom-parts/" + builtin, Map.of("label", "内置改名" + tag(), "sort", 8), access, null).code()).isZero();
        assertThat(item(get("/api/bom-parts", access), builtin).path("builtin").booleanValue()).isTrue();
    }

    @Test void everyManagementOperationRequiresBasicPermission() throws Exception {
        String access = login(account(false), null).access();
        assertThat(get("/api/bom-parts", access).code()).isEqualTo(403);
        assertThat(call("POST", "/api/bom-parts", Map.of("label", "无权部位"), access, null).code()).isEqualTo(403);
        assertThat(call("PUT", "/api/bom-parts/BODY", Map.of("label", "大身", "sort", 1), access, null).code()).isEqualTo(403);
        for (String action : List.of("enable", "disable"))
            assertThat(call("POST", "/api/bom-parts/BODY/" + action, Map.of(), access, null).code()).isEqualTo(403);
    }

    @Test void concurrentSameNameCreatesExactlyOneOption() throws Exception {
        String access = login(account(true), false).access(), label = "并发部位" + tag();
        cleanups.push(() -> {
            jdbc.update("DELETE FROM sys_dict_data WHERE type_code='bom_part' AND label=?", label);
            cache.evictAfterCommit("bom_part");
        });
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> { start.await(); return call("POST", "/api/bom-parts", Map.of("label", label), access, null); });
            var second = pool.submit(() -> { start.await(); return call("POST", "/api/bom-parts", Map.of("label", " " + label + " "), access, null); });
            start.countDown();
            assertThat(List.of(first.get(15, TimeUnit.SECONDS).code(), second.get(15, TimeUnit.SECONDS).code()))
                    .containsExactlyInAnyOrder(0, 1000);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sys_dict_data WHERE type_code='bom_part' AND label=? AND NOT deleted", Integer.class, label)).isEqualTo(1);
    }
}
