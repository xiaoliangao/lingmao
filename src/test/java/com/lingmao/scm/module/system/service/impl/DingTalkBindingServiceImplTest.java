package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkClient;
import com.lingmao.scm.common.dingtalk.DingTalkClient.DingTalkException;
import com.lingmao.scm.common.dingtalk.DingTalkClient.Member;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.system.dto.DingTalkUserVO;
import com.lingmao.scm.module.system.dto.DingTalkUsersVO;
import com.lingmao.scm.module.system.service.impl.DingTalkRecipients.UserRow;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 管理后台看、改系统用户和钉钉的对应（RFC 022 §3.1） */
class DingTalkBindingServiceImplTest {

    private final DingTalkClient client = mock(DingTalkClient.class);
    private final DingTalkDirectory directory = mock(DingTalkDirectory.class);
    private final DingTalkRecipients recipients = mock(DingTalkRecipients.class);
    private final DingTalkBindingServiceImpl service = new DingTalkBindingServiceImpl(client, directory, recipients);

    private static final List<Member> MEMBERS = List.of(new Member("u1", "张三", List.of()), new Member("u2", "李四", List.of("生产部")),
            new Member("u3", "李四", List.of("采购部")));

    /**
     * 规则：每个账号一个状态——对上的人还在通讯录里 BOUND、不在了 GONE；没对上的看能不能按名字对（READY / NONE / MANY）；
     * 没对上的排在前面；通讯录取不到时照样列，没对上的是 UNKNOWN、原因写出来
     */
    @Test
    void users_states() {
        when(client.configured()).thenReturn(true);
        when(directory.members(false)).thenReturn(MEMBERS);
        when(recipients.reachableUsers()).thenReturn(List.of(
                new UserRow(1, "a", "张三", true, null, null, null),
                new UserRow(2, "b", "李四", true, null, null, null),
                new UserRow(3, "c", "王五", true, null, null, null),
                new UserRow(4, "d", "赵六", true, "u1", "张三", "MANUAL"),
                new UserRow(5, "e", "钱七", true, "gone", "钱七", "NAME")));

        DingTalkUsersVO vo = service.users();
        assertThat(vo.directoryError()).isNull();
        assertThat(vo.memberCount()).isEqualTo(3);
        assertThat(vo.rows()).extracting(DingTalkUserVO::nickname, DingTalkUserVO::state).containsExactly(
                tuple("钱七", "GONE"), tuple("李四", "MANY"),
                tuple("王五", "NONE"), tuple("张三", "READY"),
                tuple("赵六", "BOUND"));

        when(directory.members(false)).thenThrow(new DingTalkException(DingTalkClient.EXPLAINED, "钉钉应用没开通「通讯录部门成员读权限」"));
        DingTalkUsersVO failed = service.users();
        assertThat(failed.directoryError()).contains("通讯录部门成员读权限");
        assertThat(failed.memberCount()).isNull();
        assertThat(failed.rows()).filteredOn(r -> r.dingUserId() == null).extracting(DingTalkUserVO::state).containsOnly("UNKNOWN");
    }

    /** 规则：手动选的人要在应用通讯录范围里（缓存里没有再拉一次最新的），不在的不存；停用、工厂账号不能选 */
    @Test
    void bind_mustBeInDirectory() {
        when(client.configured()).thenReturn(true);
        when(directory.members(false)).thenReturn(MEMBERS);
        when(directory.members(true)).thenReturn(MEMBERS);
        when(recipients.reachableUsers()).thenReturn(List.of(new UserRow(2, "b", "李四", true, null, null, null)));

        service.bind(2, "u3");
        verify(recipients).bind(2, MEMBERS.get(2), "MANUAL");

        assertThatThrownBy(() -> service.bind(2, "nobody")).isInstanceOf(BizException.class).hasMessageContaining("没有这个人");
        assertThatThrownBy(() -> service.bind(9, "u1")).isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(404));
    }

    /** 规则：每天货期预警前的那一遍——钉钉没配不去拉，钉钉报错只记日志不往外抛（预警照发已经对上的人） */
    @Test
    void matchQuietly_neverThrows() {
        when(client.configured()).thenReturn(false);
        service.matchQuietly();
        verify(recipients, never()).matchAll(false);

        when(client.configured()).thenReturn(true);
        when(recipients.matchAll(false)).thenThrow(new DingTalkException(-1, "连不上钉钉"));
        assertThatCode(service::matchQuietly).doesNotThrowAnyException();
        verify(recipients, never()).bind(anyLong(), any(), anyString());
    }
}
