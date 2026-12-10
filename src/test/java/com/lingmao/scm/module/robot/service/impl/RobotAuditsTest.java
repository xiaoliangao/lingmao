package com.lingmao.scm.module.robot.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.module.biz.dto.ApprovalView;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.ApprovalService;
import com.lingmao.scm.module.order.dto.OrderAuditReq;
import com.lingmao.scm.module.order.dto.OrderQuery;
import com.lingmao.scm.module.order.dto.OrderRowVO;
import com.lingmao.scm.module.order.service.OrderChangeService;
import com.lingmao.scm.module.order.service.OrderService;
import com.lingmao.scm.module.production.service.ProductionOrderService;
import com.lingmao.scm.module.purchase.service.PurchaseOrderService;
import com.lingmao.scm.module.robot.dto.PendingDoc;
import com.lingmao.scm.module.system.service.OperLogService;
import com.lingmao.scm.security.LoginUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 钉钉里的待我审核和审单（RFC 035 §3.3） */
@ExtendWith(MockitoExtension.class)
class RobotAuditsTest {

    @Mock
    private OrderService orderService;
    @Mock
    private OrderChangeService changeService;
    @Mock
    private PurchaseOrderService purchaseService;
    @Mock
    private ProductionOrderService productionService;
    @Mock
    private ApprovalService approvalService;
    @Mock
    private OperLogService operLogService;
    @InjectMocks
    private RobotAudits audits;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    /** 规则：只查有列表权限的那几种，和首页的待我审核一样用 auditForMe + 待审核；需求订单的承诺交期没有就用要求交期 */
    @Test
    void pendingOnlyListsPermittedKinds() {
        login("order:order:list");
        OrderRowVO row = new OrderRowVO();
        row.setId(5L);
        row.setNo("DD001");
        row.setVersion(2);
        row.setTotalQty(300);
        row.setRequiredDate(LocalDate.of(2026, 12, 30));
        row.setCreateTime(OffsetDateTime.parse("2026-12-10T09:00:00+08:00"));
        when(orderService.page(any())).thenReturn(new PageResult<>(List.of(row), 1));

        RobotAudits.Listing listing = audits.pending(20);

        ArgumentCaptor<OrderQuery> q = ArgumentCaptor.forClass(OrderQuery.class);
        verify(orderService).page(q.capture());
        assertThat(q.getValue().isAuditForMe()).isTrue();
        assertThat(listing.total()).isEqualTo(1);
        PendingDoc d = listing.docs().getFirst();
        assertThat(d.title()).isEqualTo("需求订单 DD001");
        assertThat(d.commitDate()).isEqualTo(LocalDate.of(2026, 12, 30));
        assertThat(d.summary()).isEqualTo("300 件 · 承诺交期 12-30");
        verifyNoInteractions(purchaseService, productionService, changeService);
    }

    /** 规则：照列出来时的版本号审；需求订单带承诺交期；多级审批还没完的写等谁 */
    @Test
    void approveUsesListedVersion() {
        login();
        PendingDoc d = new PendingDoc(BizType.ORDER, null, 5, "需求订单", "DD001", "", 2, LocalDate.of(2026, 12, 30));
        when(approvalService.supports(BizType.ORDER)).thenReturn(true);
        when(approvalService.view(BizType.ORDER, 5)).thenReturn(new ApprovalView(1, List.of(), "第 2 级 · 业务主管", false));

        RobotAudits.Outcome o = audits.approve(d);

        verify(orderService).audit(5, new OrderAuditReq(2, LocalDate.of(2026, 12, 30)));
        assertThat(o.ok()).isTrue();
        assertThat(o.note()).isEqualTo("这一级过了，等第 2 级 · 业务主管");
        verify(operLogService).record("需求订单", "审核（钉钉）", "dingtalk://ORDER/5", null);
    }

    /** 规则：版本对不上（中间被别人审了、撤回改过）这一张不审，说回「待审」重新看；别的业务错误用原话 */
    @Test
    void staleVersionIsNotApproved() {
        login();
        PendingDoc d = new PendingDoc(BizType.PURCHASE_ORDER, null, 8, "采购单", "CG001", "", 4, null);
        doThrow(new BizException(ErrorCodes.STATE_CHANGED, "状态已变化，请刷新后再试"))
                .when(purchaseService).act(8, "audit", new DocActionReq(4, null));
        assertThat(audits.approve(d).note()).startsWith("变了");

        PendingDoc p = new PendingDoc(BizType.PRODUCTION_ORDER, "OUTSOURCE", 9, "外发加工单", "JG001", "", 1, null);
        doThrow(new BizException(403, "现在是第 2 级，等生产经理审")).when(productionService).act(eq(9L), eq("audit"), any());
        RobotAudits.Outcome o = audits.approve(p);
        assertThat(o.ok()).isFalse();
        assertThat(o.note()).isEqualTo("现在是第 2 级，等生产经理审");
        verify(operLogService).record(eq("生产单"), eq("审核（钉钉）"), eq("dingtalk://PRODUCTION_ORDER/9"), any(BizException.class));
    }

    /** 规则：变更单的审核、驳回要变更单审核权限（网页接口的 @PreAuthorize），没有就不调 */
    @Test
    void changeNeedsAuditPermission() {
        login("order:change:list");
        PendingDoc d = new PendingDoc(BizType.ORDER_CHANGE, null, 3, "订单变更单", "BG001", "", 1, null);
        assertThat(audits.approve(d).ok()).isFalse();
        assertThat(audits.reject(d, "不改了").note()).isEqualTo("没有审订单变更单的权限");
        verify(changeService, never()).act(anyLong(), anyString(), any());
    }

    private static void login(String... perms) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser(7L, null), null,
                Arrays.stream(perms).map(SimpleGrantedAuthority::new).toList()));
    }
}
