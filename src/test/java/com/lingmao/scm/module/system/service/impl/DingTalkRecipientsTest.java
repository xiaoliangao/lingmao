package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkClient.Member;
import com.lingmao.scm.module.system.service.impl.DingTalkRecipients.UserRow;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DingTalkRecipientsTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DingTalkDirectory directory = mock(DingTalkDirectory.class);
    private final DingTalkRecipients recipients = new DingTalkRecipients(jdbc, directory, new DingTalkSelfBind(jdbc, Clock.systemUTC()));
    private final UserRow unbound = new UserRow(7, "user", "张三", true, null, null, null);
    private final Member candidate = new Member("candidate", "张三", List.of());

    @Test
    void confirmedWhileLookingUpDirectoryUsesNewRecipient() {
        var row = new AtomicReference<>(unbound);
        when(jdbc.query(contains("WHERE id = ?"), org.mockito.ArgumentMatchers.<RowMapper<UserRow>>any(), eq(7L)))
                .thenAnswer(i -> List.of(row.get()));
        when(jdbc.query(contains("ORDER BY nickname"), org.mockito.ArgumentMatchers.<RowMapper<UserRow>>any()))
                .thenAnswer(i -> List.of(row.get()));
        when(directory.members(false)).thenAnswer(i -> {
            row.set(new UserRow(7, "user", "张三", true, "confirmed", "张三", "CONFIRMED"));
            return List.of(candidate);
        });

        assertThat(recipients.resolve(7L)).isEqualTo("confirmed");
        verify(jdbc).update(contains("dingtalk_user_id IS NULL"), eq("candidate"), eq("张三"), eq(7L), eq("张三"), eq("candidate"));
    }

    @Test
    void lostRaceDoesNotCountAsMatched() {
        when(directory.members(true)).thenReturn(List.of(candidate));
        when(jdbc.query(contains("ORDER BY nickname"), org.mockito.ArgumentMatchers.<RowMapper<UserRow>>any()))
                .thenReturn(List.of(unbound));
        assertThat(recipients.matchAll(true)).isZero();
        verify(jdbc).update(contains("dingtalk_user_id IS NULL"), eq("candidate"), eq("张三"), eq(7L), eq("张三"), eq("candidate"));
    }
}
