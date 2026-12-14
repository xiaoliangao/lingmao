package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.IntegrationTest;
import com.lingmao.scm.common.dingtalk.DingTalkClient.Member;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 钉钉按名字对应在真库上（RFC 022 §3.1，V74）：钉钉通讯录用假的，SQL、约束是真的 */
@IntegrationTest
class DingTalkRecipientsIT {

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DingTalkSelfBind bindings;

    /**
     * 规则：发消息时没对上的按名字对，对上记下 userid、钉钉名字、NAME，以后直接用；系统里重名的不自动对；
     * "按名字对一遍"只对能对上的；手动选记 MANUAL；dingtalk_bind 只收 NAME、MANUAL；停用的不发
     */
    @Test
    void resolveAndMatchByName() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        long a = user("甲" + tag);
        long b1 = user("乙" + tag);
        long b2 = user("乙" + tag);
        long c = user("丙" + tag);
        DingTalkDirectory directory = mock(DingTalkDirectory.class);
        List<Member> members = List.of(new Member("ding-a-" + tag, "甲 " + tag, List.of("生产部")),
                new Member("ding-b-" + tag, "乙" + tag, List.of()), new Member("ding-c-" + tag, "丙" + tag, List.of()));
        when(directory.members(false)).thenReturn(members);
        when(directory.members(true)).thenReturn(members);
        DingTalkRecipients recipients = new DingTalkRecipients(jdbc, directory, bindings);

        assertThat(recipients.resolve(a)).isEqualTo("ding-a-" + tag);
        assertThat(jdbc.queryForMap("SELECT dingtalk_user_id, dingtalk_name, dingtalk_bind FROM sys_user WHERE id = ?", a))
                .isEqualTo(Map.of("dingtalk_user_id", "ding-a-" + tag, "dingtalk_name", "甲 " + tag, "dingtalk_bind", "NAME"));

        assertThatThrownBy(() -> recipients.resolve(b1)).isInstanceOf(DingTalkRecipients.NoRecipient.class)
                .hasMessageContaining("系统里有 2 个账号都叫「乙" + tag + "」");

        assertThat(recipients.matchAll(true)).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT dingtalk_user_id FROM sys_user WHERE id = ?", String.class, c)).isEqualTo("ding-c-" + tag);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sys_user WHERE id IN (?, ?) AND dingtalk_user_id IS NOT NULL", Integer.class, b1, b2))
                .isZero();

        recipients.bind(b2, members.get(1), "MANUAL");
        assertThat(recipients.resolve(b2)).isEqualTo("ding-b-" + tag);
        assertThat(jdbc.queryForObject("SELECT dingtalk_bind FROM sys_user WHERE id = ?", String.class, b2)).isEqualTo("MANUAL");
        assertThatThrownBy(() -> jdbc.update("UPDATE sys_user SET dingtalk_bind = 'MOBILE' WHERE id = ?", b2))
                .isInstanceOf(DataIntegrityViolationException.class);

        recipients.bind(b2, null, null);
        assertThat(jdbc.queryForObject("SELECT dingtalk_user_id FROM sys_user WHERE id = ?", String.class, b2)).isNull();

        jdbc.update("UPDATE sys_user SET status = 0 WHERE id = ?", a);
        assertThatThrownBy(() -> recipients.resolve(a)).isInstanceOf(DingTalkRecipients.NoRecipient.class)
                .hasMessageContaining("已停用");
    }

    @Test
    void confirmationDuringLookupWinsOverNameAndCannotBeClaimedByAnotherUser() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        long id = user("甲" + tag);
        long other = user("乙" + tag);
        var directory = mock(DingTalkDirectory.class);
        var recipients = new DingTalkRecipients(jdbc, directory, bindings);
        String staff = "confirmed-" + tag;
        String code = bindings.issue(id);
        when(directory.members(false)).thenAnswer(c -> {
            bindings.confirm(staff, "甲", code);
            return List.of(new Member("candidate-" + tag, "甲" + tag, List.of()));
        });
        assertThat(recipients.resolve(id)).isEqualTo(staff);
        assertThat(bindings.confirmedUser(staff)).isEqualTo(id);
        assertThat(bindings.bindByName(other, "乙" + tag, new Member(staff, "乙" + tag, List.of()))).isFalse();
        jdbc.update("UPDATE sys_user SET status=0 WHERE id=?", other);
        assertThat(bindings.bindByName(other, "乙" + tag, new Member("other-" + tag, "乙" + tag, List.of()))).isFalse();
    }

    private long user(String nickname) {
        return jdbc.queryForObject("INSERT INTO sys_user (username, password, nickname) VALUES (?, 'x', ?) RETURNING id", Long.class,
                "it-ding-" + UUID.randomUUID().toString().substring(0, 12), nickname);
    }
}
