package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.system.service.DingTalkRobotService;
import com.lingmao.scm.security.SharedRateLimiter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 本人确认绑定（RFC 035 §3.2）：试太多次不查库；机器人没开拿不到数字 */
@ExtendWith(MockitoExtension.class)
class DingTalkSelfBindServiceImplTest {

    @Mock
    private DingTalkSelfBind store;
    @Mock
    private DingTalkRobotService robot;
    @Mock
    private SharedRateLimiter limiter;

    private DingTalkSelfBindServiceImpl service() {
        return new DingTalkSelfBindServiceImpl(store, robot, limiter, Clock.systemDefaultZone());
    }

    /** 规则：同一个钉钉号 10 分钟最多试 5 次，超了直接说等几分钟，不去对数字 */
    @Test
    void tooManyTries() {
        when(limiter.acquire("dingtalk-bind:s1", DingTalkSelfBindServiceImpl.TRIES, DingTalkSelfBindServiceImpl.TRY_WINDOW)).thenReturn(130L);
        assertThatThrownBy(() -> service().confirm("s1", "张三", "123456"))
                .isInstanceOf(BizException.class).hasMessage("试太多次了，3 分钟以后再发");
        verify(store, never()).confirm(anyString(), anyString(), anyString());
    }

    /** 规则：绑好了回系统账号的名字；同一个钉钉号同时绑两个账号、撞了唯一索引的，说清楚要先解绑 */
    @Test
    void confirmedReply() {
        when(limiter.acquire("dingtalk-bind:s1", DingTalkSelfBindServiceImpl.TRIES, DingTalkSelfBindServiceImpl.TRY_WINDOW)).thenReturn(0L);
        when(store.confirm("s1", "张三", "123456")).thenReturn(new DingTalkSelfBind.Confirmed(7L, "张三"));
        assertThat(service().confirm("s1", "张三", "123456")).startsWith("绑好了：系统账号 **张三**。");

        when(store.confirm("s1", "张三", "654321")).thenThrow(new DuplicateKeyException("uk_sys_user_dingtalk_confirmed"));
        assertThatThrownBy(() -> service().confirm("s1", "张三", "654321"))
                .isInstanceOf(BizException.class).hasMessageContaining("先回「解绑」");
    }

    /** 规则：机器人没开时拿不到数字（发了也没人收） */
    @Test
    void noCodeWhenRobotOff() {
        when(robot.enabled()).thenReturn(false);
        assertThatThrownBy(() -> service().issueCode(7L)).isInstanceOf(BizException.class);
        verify(store, never()).issue(anyLong());
    }
}
