package com.lingmao.scm.module.basic.service.impl;

import com.lingmao.scm.Rfc024HttpTestSupport;
import com.lingmao.scm.TestColors;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RecentColorsHttpIT extends Rfc024HttpTestSupport {
    private long category() {
        long id = jdbc.queryForObject("INSERT INTO bas_category(name,level) VALUES (?,1) RETURNING id", Long.class, "颜色测试" + tag());
        cleanups.push(() -> jdbc.update("DELETE FROM bas_category WHERE id=?", id));
        return id;
    }

    private long color() {
        long id = TestColors.insert(jdbc, "最近颜色" + tag());
        cleanups.push(() -> jdbc.update("DELETE FROM bas_color WHERE id=?", id));
        return id;
    }

    private long sample(long category, String time, long... colors) {
        long id = jdbc.queryForObject("""
                INSERT INTO dev_sample(code,name,brand,category_id,year,season,source,create_time)
                VALUES (?,?,'TEST',?,2027,'SPRING','SELF',?) RETURNING id
                """, Long.class, "S" + tag(), "测试样衣", category, OffsetDateTime.parse(time));
        cleanups.push(() -> {
            jdbc.update("DELETE FROM dev_sample_color WHERE sample_id=?", id);
            jdbc.update("DELETE FROM dev_sample WHERE id=?", id);
        });
        for (int seq = 0; seq < colors.length; seq++)
            jdbc.update("INSERT INTO dev_sample_color(sample_id,color_id,seq) VALUES (?,?,?)", id, colors[seq], seq);
        return id;
    }

    private long style(long category, long... colors) {
        long group = jdbc.queryForObject("INSERT INTO bas_size_group(name) VALUES (?) RETURNING id", Long.class, "颜色尺码" + tag());
        cleanups.push(() -> jdbc.update("DELETE FROM bas_size_group WHERE id=?", group));
        long id = jdbc.queryForObject("""
                INSERT INTO sty_style(code,name,style_class,brand,category_id,year,season,source,size_group_id,create_time)
                VALUES (?,?,'FS','TEST',?,2027,'SPRING','SELF',?,'2090-01-02T00:00:00Z') RETURNING id
                """, Long.class, "ST" + tag(), "测试款式", category, group);
        cleanups.push(() -> {
            jdbc.update("DELETE FROM sty_style_color WHERE style_id=?", id);
            jdbc.update("DELETE FROM sty_style WHERE id=?", id);
        });
        for (int seq = 0; seq < colors.length; seq++)
            jdbc.update("INSERT INTO sty_style_color(style_id,color_id,seq) VALUES (?,?,?)", id, colors[seq], seq);
        return id;
    }

    private List<Long> ids(Reply reply) {
        assertThat(reply.code()).isZero();
        List<Long> ids = new ArrayList<>();
        reply.data().forEach(n -> ids.add(Long.valueOf(n.path("id").stringValue())));
        return ids;
    }

    @Test void mergesSamplesAndStyleByCreationTimeDeduplicatesAndExcludesDisabledColors() throws Exception {
        String access = login(account(false), null).access();
        long category = category(), green = color(), blue = color(), red = color();
        sample(category, "2090-01-01T00:00:00Z", green, red);
        style(category, blue, red);
        sample(category, "2090-01-03T00:00:00Z", red);

        assertThat(ids(get("/api/colors/recent?limit=3", access))).containsExactly(red, blue, green);
        jdbc.update("UPDATE bas_color SET status=0 WHERE id=?", red);
        assertThat(ids(get("/api/colors/recent", access))).startsWith(blue, green).doesNotContain(red);
        assertThat(get("/api/colors/recent", null).code()).isEqualTo(401);
    }

    @Test void limitsDefaultTwelveAndCapsRequestsAtThirty() throws Exception {
        String access = login(account(false), false).access();
        long category = category();
        long[] colors = java.util.stream.LongStream.range(0, 35).map(i -> color()).toArray();
        style(category, colors);
        assertThat(ids(get("/api/colors/recent", access))).hasSize(12);
        assertThat(ids(get("/api/colors/recent?limit=200", access))).hasSize(30);
    }
}
