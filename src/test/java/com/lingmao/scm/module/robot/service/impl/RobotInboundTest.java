package com.lingmao.scm.module.robot.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkClient;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.robot.dto.PendingDoc;
import com.lingmao.scm.module.system.service.DingTalkSelfBindService;
import com.lingmao.scm.security.JwtAuthFilter;
import com.lingmao.scm.security.LoginUser;
import com.lingmao.scm.security.RunAs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 钉钉私聊（RFC 035 §3.1–§3.3）：认人、认命令、按列出来的清单审 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RobotInboundTest {

    private static final String HOOK = "https://oapi.dingtalk.com/robot/sendBySession?session=x";
    private final JsonMapper json = JsonMapper.builder().build();

    @Mock
    private DingTalkSelfBindService selfBind;
    @Mock
    private RunAs runAs;
    @Mock
    private RobotAudits audits;
    @Mock
    private AssistantRelay assistant;
    @Mock
    private DingTalkClient client;

    private RobotReply reply;
    private RobotSessions sessions;
    private RobotInbound inbound;

    private final PendingDoc order = new PendingDoc(BizType.ORDER, null, 11, "需求订单", "DD001", "ST1 · 300 件", 3, LocalDate.of(2026, 12, 30));
    private final PendingDoc purchase = new PendingDoc(BizType.PURCHASE_ORDER, null, 11, "采购单", "CG001", "甲供应商", 5, null);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        sessions = new RobotSessions(Clock.systemDefaultZone());
        reply = spy(new RobotReply(client));
        inbound = new RobotInbound(selfBind, runAs, audits, sessions, assistant, reply);
        when(runAs.call(anyLong(), any())).thenAnswer(inv -> ((Supplier<Object>) inv.getArgument(1)).get());
        when(selfBind.confirmedUser("staff1")).thenReturn(7L);
    }

    /** 规则：群聊、没绑定（或只是按名字对上）的人只回一句，不查、不审、不问助手 */
    @Test
    void groupAndUnboundAreRefused() {
        inbound.onBotMessage(msg("2", "staff1", "待审"));
        verify(reply).text(eq(HOOK), argThat(s -> s.contains("私聊")));

        when(selfBind.confirmedUser("staff2")).thenReturn(null);
        inbound.onBotMessage(msg("1", "staff2", "这周要交的订单"));
        verify(reply).text(HOOK, RobotInbound.UNBOUND);
        verify(audits, never()).pending(any(Integer.class));
        verify(assistant, never()).ask(anyLong(), anyString(), anyString(), anyString());
    }

    /** 规则：6 位数字交给绑定，钉钉号是钉钉推来的发消息的人；对不上把原因回给他 */
    @Test
    void bindCode() {
        when(selfBind.confirmedUser("staff2")).thenReturn(null);
        when(selfBind.confirm("staff2", "张三", "123456")).thenThrow(new BizException("这个数字不对或者过期了"));
        inbound.onBotMessage(msg("1", "staff2", "123456"));
        verify(reply).text(HOOK, "这个数字不对或者过期了");
    }

    /** 规则：绑好了的人发 6 位数字不当绑定（不换账号、不耗次数）；没有助手权限的不去换令牌 */
    @Test
    void boundCodeAndAssistantPermission() {
        inbound.onBotMessage(msg("1", "staff1", "654321"));
        verify(reply).text(HOOK, RobotInbound.ALREADY_BOUND);
        verify(selfBind, never()).confirm(anyString(), anyString(), anyString());

        inbound.onBotMessage(msg("1", "staff1", "这周要交的订单"));
        verify(reply).text(HOOK, RobotInbound.NO_ASSISTANT);
        verify(assistant, never()).ask(anyLong(), anyString(), anyString(), anyString());

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser(7L, null), null,
                List.of(new SimpleGrantedAuthority(JwtAuthFilter.ASSISTANT_PERM))));
        try {
            inbound.onBotMessage(msg("1", "staff1", "这周要交的订单"));
        } finally {
            SecurityContextHolder.clearContext();
        }
        verify(assistant).ask(7L, "staff1", HOOK, "这周要交的订单");
    }

    /**
     * 规则：先「待审」才能按编号审；审的是列出来的那几张（带列出来时的版本号）；审过的再「全部通过」跳过；
     * 一张没成的逐条写原因，没有的编号也说
     */
    @Test
    void approveFromListing() {
        inbound.onBotMessage(msg("1", "staff1", "通过 1"));
        verify(reply).text(eq(HOOK), argThat(s -> s.startsWith("先回「待审」")));

        when(audits.pending(RobotInbound.LIST_LIMIT)).thenReturn(new RobotAudits.Listing(List.of(order, purchase), 2));
        inbound.onBotMessage(msg("1", "staff1", "待审"));
        verify(client).replySession(eq(HOOK), anyString(), argThat(s -> s.contains("1. 需求订单 DD001 · ST1 · 300 件") && s.contains("2. 采购单 CG001")));

        when(audits.approve(order)).thenReturn(new RobotAudits.Outcome(order, true, "这一级过了，等第 2 级 · 业务主管"));
        when(audits.approve(purchase)).thenReturn(new RobotAudits.Outcome(purchase, false, "变了（被别人审过、撤回或改过），回「待审」重新看"));
        inbound.onBotMessage(msg("1", "staff1", "通过 1 2 5"));
        verify(reply).text(eq(HOOK), argThat(s -> s.contains("**通过了 1 张**") && s.contains("需求订单 DD001（这一级过了")
                && s.contains("**没成 2 张**") && s.contains("采购单 CG001：变了") && s.contains("第 5 张：清单里没有")));

        inbound.onBotMessage(msg("1", "staff1", "全部通过"));
        verify(audits, times(1)).approve(order);
        verify(audits, times(2)).approve(purchase);
    }

    @Test
    void failedListingBlocksAllAuditCommands() {
        when(audits.pending(RobotInbound.LIST_LIMIT)).thenReturn(new RobotAudits.Listing(List.of(order), 1));
        doThrow(new DingTalkClient.DingTalkException(-1, "超时")).doNothing().when(client).replySession(anyString(), anyString(), anyString());
        inbound.onBotMessage(msg("1", "staff1", "待审"));
        for (String command : List.of("通过 1", "全部通过", "驳回 1 数量不对")) {
            inbound.onBotMessage(msg("1", "staff1", command));
        }
        verify(reply, times(3)).text(eq(HOOK), argThat(text -> text.contains("待审") && text.contains("没发到")));
        verify(audits, never()).approve(any());
        verify(audits, never()).reject(any(), anyString());
    }

    @Test
    void failedRefreshInvalidatesBothListsUntilNextSuccessfulDelivery() {
        when(audits.pending(RobotInbound.LIST_LIMIT)).thenReturn(new RobotAudits.Listing(List.of(order), 1),
                new RobotAudits.Listing(List.of(purchase, order), 2));
        doNothing().doThrow(new DingTalkClient.DingTalkException(123, "发送失败")).doNothing()
                .when(client).replySession(eq(HOOK), anyString(), argThat(text -> text.startsWith("**等你审的")));
        inbound.onBotMessage(msg("1", "staff1", "待审"));
        assertThat(sessions.pending(7)).containsExactly(order);
        inbound.onBotMessage(msg("1", "staff1", "待审"));
        assertThat(sessions.pending(7)).isNull();
        inbound.onBotMessage(msg("1", "staff1", "通过 1"));
        verify(audits, never()).approve(any());
        verify(reply).text(eq(HOOK), argThat(text -> text.contains("「待审」重新看")));

        inbound.onBotMessage(msg("1", "staff1", "待审"));
        when(audits.approve(purchase)).thenReturn(new RobotAudits.Outcome(purchase, true, null));
        inbound.onBotMessage(msg("1", "staff1", "通过 1"));
        inbound.onBotMessage(msg("1", "staff1", "通过 1"));
        verify(audits).approve(purchase);
        verify(audits, never()).approve(order);
        verify(reply).text(eq(HOOK), argThat(text -> text.contains("采购单 CG001：刚才已经处理过了")));
    }

    @Test
    void deliveryHoldsUserLockAndPublishesOnlyAfterSuccess() {
        when(audits.pending(RobotInbound.LIST_LIMIT)).thenReturn(new RobotAudits.Listing(List.of(order), 1));
        doAnswer(invocation -> {
            assertThat(sessions.lock(7).isHeldByCurrentThread()).isTrue();
            assertThat(sessions.pending(7)).isNull();
            return null;
        }).when(client).replySession(anyString(), anyString(), anyString());
        inbound.onBotMessage(msg("1", "staff1", "待审"));
        verify(client).replySession(eq(HOOK), anyString(), anyString());
        assertThat(sessions.pending(7)).containsExactly(order);
    }

    /** 规则：驳回要编号和原因，缺了问回去、不驳；驳回成功说已告诉提交的人 */
    @Test
    void rejectNeedsReason() {
        when(audits.pending(RobotInbound.LIST_LIMIT)).thenReturn(new RobotAudits.Listing(List.of(order), 1));
        inbound.onBotMessage(msg("1", "staff1", "待审"));
        inbound.onBotMessage(msg("1", "staff1", "驳回 1"));
        verify(reply).text(eq(HOOK), argThat(s -> s.startsWith("驳回要写原因")));
        verify(audits, never()).reject(any(), anyString());

        when(audits.reject(order, "数量不对")).thenReturn(new RobotAudits.Outcome(order, true, null));
        inbound.onBotMessage(msg("1", "staff1", "驳回 1 数量不对"));
        verify(reply).text(HOOK, "驳回了 需求订单 DD001，已告诉提交的人。");
    }

    /** 规则：账号不能用（停用、要改初始密码）时说原因，不去问助手 */
    @Test
    void deniedAccount() {
        doThrow(new RunAs.Denied("请先在系统里修改管理员给的初始密码")).when(runAs).call(anyLong(), any());
        inbound.onBotMessage(msg("1", "staff1", "这周要交的订单"));
        verify(reply).text(HOOK, "请先在系统里修改管理员给的初始密码");
        verify(assistant, never()).ask(anyLong(), anyString(), anyString(), anyString());
    }

    private JsonNode msg(String conversationType, String staffId, String text) {
        return json.readTree("""
                {"conversationType":"%s","senderStaffId":"%s","senderNick":"张三","msgtype":"text",
                 "text":{"content":"%s"},"sessionWebhook":"%s"}
                """.formatted(conversationType, staffId, text, HOOK));
    }
}
