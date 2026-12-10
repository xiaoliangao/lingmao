package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.IntegrationTest;
import com.lingmao.scm.common.exception.BizException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 本人确认绑定钉钉在真库上（RFC 035 §3.2、V81） */
@IntegrationTest
class DingTalkSelfBindIT {

    @Autowired
    private DingTalkSelfBind bind;

    @Autowired
    private JdbcTemplate jdbc;

    /**
     * 规则：数字发对了记成 CONFIRMED、数字用过就删；别的账号按名字对上了这个钉钉号的清掉；机器人按钉钉号认得出本人。
     * 已经确认给别的账号的钉钉号不让绑（数字还留着），解绑以后再发同一个数字就绑上
     */
    @Test
    void confirmRefusesTakeoverUntilUnbound() {
        long a = user("a");
        long b = user("b");
        long c = user("c");
        String staff = "staff-" + UUID.randomUUID();
        jdbc.update("UPDATE sys_user SET dingtalk_user_id = ?, dingtalk_name = '张三', dingtalk_bind = 'NAME' WHERE id = ?", staff, c);

        String code = bind.issue(a);
        assertThat(code).matches("\\d{6}");
        DingTalkSelfBind.Confirmed first = bind.confirm(staff, "张三", code);
        assertThat(first.userId()).isEqualTo(a);
        assertThat(row(a)).containsEntry("dingtalk_bind", "CONFIRMED").containsEntry("dingtalk_user_id", staff);
        assertThat(row(c).get("dingtalk_user_id")).isNull();
        assertThat(bind.confirmedUser(staff)).isEqualTo(a);
        assertThatThrownBy(() -> bind.confirm(staff, "张三", code)).isInstanceOf(BizException.class);

        String forB = bind.issue(b);
        assertThatThrownBy(() -> bind.confirm(staff, "张三", forB)).isInstanceOf(BizException.class).hasMessageContaining("先回「解绑」");
        assertThat(bind.confirmedUser(staff)).isEqualTo(a);

        assertThat(bind.unbindStaff(staff)).isEqualTo(1);
        assertThat(bind.confirmedUser(staff)).isNull();
        assertThat(bind.confirm(staff, "张三", forB).userId()).isEqualTo(b);
        assertThat(bind.confirmedUser(staff)).isEqualTo(b);
    }

    /** 规则：过期的数字不认；同一个人再拿一个，旧的作废；一个钉钉号不能确认给两个账号（部分唯一索引） */
    @Test
    void expiredReplacedAndUnique() {
        long a = user("d");
        long b = user("e");
        String old = bind.issue(a);
        String fresh = bind.issue(a);
        if (!old.equals(fresh)) {
            assertThatThrownBy(() -> bind.confirm("s-x", "x", old)).isInstanceOf(BizException.class);
        }
        String expired = bind.issue(b);
        jdbc.update("UPDATE sys_dingtalk_bind_code SET expires_at = now() - interval '1 minute' WHERE user_id = ?", b);
        assertThatThrownBy(() -> bind.confirm("s-y", "y", expired)).isInstanceOf(BizException.class);

        String staff = "staff-" + UUID.randomUUID();
        jdbc.update("UPDATE sys_user SET dingtalk_user_id = ?, dingtalk_bind = 'CONFIRMED' WHERE id = ?", staff, a);
        assertThatThrownBy(() -> jdbc.update("UPDATE sys_user SET dingtalk_user_id = ?, dingtalk_bind = 'CONFIRMED' WHERE id = ?", staff, b))
                .isInstanceOf(DuplicateKeyException.class);
    }

    private long user(String prefix) {
        String name = "dt_" + prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
        return jdbc.queryForObject("INSERT INTO sys_user (username, password, nickname) VALUES (?, 'x', ?) RETURNING id", Long.class, name, name);
    }

    private Map<String, Object> row(long id) {
        return jdbc.queryForMap("SELECT dingtalk_user_id, dingtalk_bind FROM sys_user WHERE id = ?", id);
    }
}
