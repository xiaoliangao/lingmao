package com.lingmao.scm.module.robot.service.impl;

import com.lingmao.scm.module.biz.dto.DocLoggedEvent;
import com.lingmao.scm.module.biz.dto.DocRef;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.ApprovalService;
import com.lingmao.scm.module.biz.service.ReferenceService;
import com.lingmao.scm.module.robot.dto.PendingDoc;
import com.lingmao.scm.module.system.dto.NotifyEvent;
import com.lingmao.scm.module.system.service.DingTalkRobotService;
import com.lingmao.scm.module.system.service.NotifyService;
import com.lingmao.scm.module.system.service.PermissionService;
import com.lingmao.scm.module.system.service.UserService;
import com.lingmao.scm.security.RunAs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 钉钉"待你审核"（RFC 035 §3.5）：轮到谁审告诉谁，查不到（数据范围外、自己建的）不发 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PendingNotifierTest {

    @Mock
    private NotifyService notifyService;
    @Mock
    private ApprovalService approvalService;
    @Mock
    private PermissionService permissionService;
    @Mock
    private ReferenceService referenceService;
    @Mock
    private UserService userService;
    @Mock
    private DingTalkRobotService robotSettings;
    @Mock
    private RunAs runAs;
    @Mock
    private RobotAudits audits;

    private PendingNotifier notifier;
    private final long[] runningAs = {0};

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-10T06:30:00Z"), ZoneId.of("Asia/Shanghai"));
        notifier = new PendingNotifier(notifyService, approvalService, permissionService, referenceService, userService, robotSettings,
                runAs, audits, clock);
        when(runAs.call(anyLong(), any())).thenAnswer(inv -> {
            runningAs[0] = inv.getArgument(0);
            return ((Supplier<Object>) inv.getArgument(1)).get();
        });
        when(userService.nicknames(List.of(1L))).thenReturn(Map.of(1L, "张三"));
        when(robotSettings.enabled()).thenReturn(true);
        when(notifyService.onDingTalk(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    /** 规则：提交到待审核、多级审批中间一级审过才算进了一级；单级的 audit、驳回不算 */
    @Test
    void whichEventsEnterALevel() {
        assertThat(PendingNotifier.entersLevel(new DocLoggedEvent(BizType.ORDER, 1, "submit", "PENDING", 1L, 9L), true)).isTrue();
        assertThat(PendingNotifier.entersLevel(new DocLoggedEvent(BizType.ORDER, 1, "audit", null, 1L, 9L), true)).isTrue();
        assertThat(PendingNotifier.entersLevel(new DocLoggedEvent(BizType.ORDER_CHANGE, 1, "audit", null, 1L, 9L), false)).isFalse();
        assertThat(PendingNotifier.entersLevel(new DocLoggedEvent(BizType.ORDER, 1, "audit", "APPROVED", 1L, 9L), true)).isFalse();
        assertThat(PendingNotifier.entersLevel(new DocLoggedEvent(BizType.ORDER, 1, "reject", "DRAFT", 1L, 9L), true)).isFalse();
    }

    /**
     * 规则：候选人是这一级的审批人，去掉刚操作的人、没对上钉钉的人；以每个人的身份查"待我审核"，查得到才发，
     * 一人一条（去重键带人），消息里写单号、摘要、谁提交的，不带内部编号
     */
    @Test
    void notifiesCandidatesWhoSeeIt() {
        when(referenceService.describe(BizType.PRODUCTION_ORDER, List.of(5L)))
                .thenReturn(Map.of(5L, new DocRef(BizType.PRODUCTION_ORDER, "OUTSOURCE", null, "外发加工单", 5, "JG001", "PENDING", "待审核", null, 1L, null)));
        PendingDoc doc = new PendingDoc(BizType.PRODUCTION_ORDER, "OUTSOURCE", 5, "外发加工单", "JG001", "甲工厂 · 500 件", 1, null);
        when(audits.find(BizType.PRODUCTION_ORDER, "OUTSOURCE", 5, "JG001")).thenAnswer(inv -> {
            if (runningAs[0] == 3L) {
                throw new IllegalStateException("查他的待我审核出错");
            }
            return runningAs[0] == 2L || runningAs[0] == 6L ? doc : null;
        });
        when(approvalService.currentApproverCandidates(BizType.PRODUCTION_ORDER, 5)).thenReturn(List.of(1L, 3L, 2L, 4L, 6L));
        when(notifyService.onDingTalk(List.of(3L, 2L, 4L, 6L))).thenReturn(List.of(3L, 2L, 4L));

        notifier.notifyLevel(new DocLoggedEvent(BizType.PRODUCTION_ORDER, 5, "submit", "PENDING", 1L, 99L));

        verify(runAs, never()).call(eq(1L), any());
        verify(runAs, never()).call(eq(6L), any());
        verify(notifyService).send(eq(NotifyEvent.AUDIT_PENDING), eq(2L), eq("PRODUCTION_ORDER:5:99:2"), eq("外发加工单 JG001 等你审"),
                argThat(md -> md.contains("甲工厂 · 500 件") && md.contains("提交：张三 12-10 14:30") && md.contains("回「待审」")),
                eq("/mobile-todo/5?type=PRODUCTION_ORDER&kind=OUTSOURCE"));
        verify(notifyService, never()).send(any(), eq(3L), anyString(), anyString(), anyString(), anyString());
        verify(notifyService, never()).send(any(), eq(6L), anyString(), anyString(), anyString(), anyString());
    }

    /** 规则：变更单单级，候选人是有变更单审核权限的人 */
    @Test
    void changeOrderCandidatesByPermission() {
        when(referenceService.describe(BizType.ORDER_CHANGE, List.of(6L)))
                .thenReturn(Map.of(6L, new DocRef(BizType.ORDER_CHANGE, null, null, "订单变更单", 6, "BG001", "PENDING", "待审核", null, 1L, null)));
        when(permissionService.userIdsWithPermission("order:change:audit")).thenReturn(List.of(4L));
        when(audits.find(BizType.ORDER_CHANGE, null, 6, "BG001"))
                .thenReturn(new PendingDoc(BizType.ORDER_CHANGE, null, 6, "订单变更单", "BG001", "DD001 · 改数量", 1, null));

        notifier.notifyLevel(new DocLoggedEvent(BizType.ORDER_CHANGE, 6, "submit", "PENDING", 1L, 100L));

        verify(notifyService).send(eq(NotifyEvent.AUDIT_PENDING), eq(4L), eq("ORDER_CHANGE:6:100:4"), anyString(), anyString(), anyString());
    }
}
