package com.lingmao.scm.module.robot.service.impl;

import com.lingmao.scm.common.doc.DocStatus;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.module.biz.dto.ApprovalView;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.ApprovalService;
import com.lingmao.scm.module.order.dto.OrderAuditReq;
import com.lingmao.scm.module.order.dto.OrderChangeQuery;
import com.lingmao.scm.module.order.dto.OrderChangeRowVO;
import com.lingmao.scm.module.order.dto.OrderQuery;
import com.lingmao.scm.module.order.dto.OrderRowVO;
import com.lingmao.scm.module.order.dto.OrderStyleRef;
import com.lingmao.scm.module.order.entity.ChangeType;
import com.lingmao.scm.module.order.service.OrderChangeService;
import com.lingmao.scm.module.order.service.OrderService;
import com.lingmao.scm.module.production.dto.ProductionQuery;
import com.lingmao.scm.module.production.dto.ProductionRowVO;
import com.lingmao.scm.module.production.service.ProductionOrderService;
import com.lingmao.scm.module.purchase.dto.PurchaseQuery;
import com.lingmao.scm.module.purchase.dto.PurchaseRowVO;
import com.lingmao.scm.module.purchase.service.PurchaseOrderService;
import com.lingmao.scm.module.robot.dto.PendingDoc;
import com.lingmao.scm.module.system.service.OperLogService;
import com.lingmao.scm.security.LoginUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 钉钉里的"待我审核"和审、驳回（RFC 035 §3.3）。都在 {@code RunAs} 里调：以本人的身份、和网页同一个 Service。
 * <p>
 * 种类和手机待办页一样：需求订单、采购单、生产单（外发加工、成品采购）、订单变更单。列表和首页的"待我审核"是同一个查询
 * （auditForMe + 待审核），所以数据范围、品类线、自己建的不能自己审都一样；没有列表权限的那种不列（首页也不列）。
 * 审的时候用列出来那一刻的版本号：中间被别人审了、撤回改过的，Service 报"状态已变化"，这一张不审
 */
@Slf4j
@Component
@RequiredArgsConstructor
class RobotAudits {

    static final String ORDER_LIST = "order:order:list";
    static final String PURCHASE_LIST = "purchase:order:list";
    static final String PRODUCTION_LIST = "production:order:list";
    static final String CHANGE_LIST = "order:change:list";
    static final String CHANGE_AUDIT = "order:change:audit";
    static final List<String> PRODUCTION_KINDS = List.of("OUTSOURCE", "BUY");
    /** 能在钉钉里审的种类 */
    static final List<BizType> TYPES = List.of(BizType.ORDER, BizType.PURCHASE_ORDER, BizType.PRODUCTION_ORDER, BizType.ORDER_CHANGE);
    private static final DateTimeFormatter MD = DateTimeFormatter.ofPattern("MM-dd");

    private final OrderService orderService;
    private final OrderChangeService changeService;
    private final PurchaseOrderService purchaseService;
    private final ProductionOrderService productionService;
    private final ApprovalService approvalService;
    private final OperLogService operLogService;

    /** 列出来的清单：最多 limit 张，新的在前（和网页的待我审核一样）；total 是一共几张 */
    record Listing(List<PendingDoc> docs, long total) {
    }

    /** 一张审没审成：ok 是成了；note 是成了的补充（"等第 2 级"）或者没成的原因 */
    record Outcome(PendingDoc doc, boolean ok, String note) {
    }

    /**
     * 等我审的，按创建时间新的在前：每种列表查最新的 limit 张（列表接口按创建时间倒序、不能换方向），合在一起再取最新的 limit 张，
     * 所以超过 limit 张时列的就是最新的那些（回执里说还有几张）
     */
    Listing pending(int limit) {
        List<Ranked> all = new ArrayList<>();
        long total = 0;
        if (LoginUser.hasAuthority(ORDER_LIST)) {
            PageResult<OrderRowVO> page = orderService.page(orderQuery(null, limit));
            total += page.getTotal();
            page.getList().forEach(o -> all.add(new Ranked(order(o), o.getCreateTime())));
        }
        if (LoginUser.hasAuthority(PURCHASE_LIST)) {
            PageResult<PurchaseRowVO> page = purchaseService.page(purchaseQuery(null, limit));
            total += page.getTotal();
            page.getList().forEach(p -> all.add(new Ranked(purchase(p), p.getCreateTime())));
        }
        if (LoginUser.hasAuthority(PRODUCTION_LIST)) {
            for (String kind : PRODUCTION_KINDS) {
                PageResult<ProductionRowVO> page = productionService.page(productionQuery(kind, null, limit));
                total += page.getTotal();
                page.getList().forEach(p -> all.add(new Ranked(production(p), p.getCreateTime())));
            }
        }
        if (LoginUser.hasAuthority(CHANGE_LIST) && LoginUser.hasAuthority(CHANGE_AUDIT)) {
            PageResult<OrderChangeRowVO> page = changeService.page(changeQuery(null, limit));
            total += page.getTotal();
            page.getList().forEach(c -> all.add(new Ranked(change(c), c.getCreateTime())));
        }
        List<PendingDoc> docs = all.stream()
                .sorted(Comparator.comparing(Ranked::sortKey).reversed())
                .limit(limit).map(Ranked::doc).toList();
        return new Listing(docs, total);
    }

    /**
     * 这张单在不在我的"待我审核"里（钉钉"待你审核"通知用，RFC 035 §3.5）：按单号查一下，在就返回它（带摘要），不在是 null。
     * 没有那种单的列表权限算不在
     */
    PendingDoc find(BizType type, String kind, long id, String no) {
        Stream<PendingDoc> rows = switch (type) {
            case ORDER -> LoginUser.hasAuthority(ORDER_LIST)
                    ? orderService.page(orderQuery(no, 20)).getList().stream().map(RobotAudits::order) : Stream.empty();
            case PURCHASE_ORDER -> LoginUser.hasAuthority(PURCHASE_LIST)
                    ? purchaseService.page(purchaseQuery(no, 20)).getList().stream().map(RobotAudits::purchase) : Stream.empty();
            case PRODUCTION_ORDER -> LoginUser.hasAuthority(PRODUCTION_LIST) && kind != null
                    ? productionService.page(productionQuery(kind, no, 20)).getList().stream().map(RobotAudits::production) : Stream.empty();
            case ORDER_CHANGE -> LoginUser.hasAuthority(CHANGE_LIST) && LoginUser.hasAuthority(CHANGE_AUDIT)
                    ? changeService.page(changeQuery(no, 20)).getList().stream().map(RobotAudits::change) : Stream.empty();
            default -> Stream.empty();
        };
        return rows.filter(d -> d.id() == id).findFirst().orElse(null);
    }

    /** 审一张（用列出来时的版本号） */
    Outcome approve(PendingDoc d) {
        try {
            switch (d.type()) {
                case ORDER -> {
                    if (d.commitDate() == null) {
                        return new Outcome(d, false, "单上没有交期，要在系统里填了承诺交期再审");
                    }
                    orderService.audit(d.id(), new OrderAuditReq(d.version(), d.commitDate()));
                }
                case PURCHASE_ORDER -> purchaseService.act(d.id(), "audit", new DocActionReq(d.version(), null));
                case PRODUCTION_ORDER -> productionService.act(d.id(), "audit", new DocActionReq(d.version(), null));
                case ORDER_CHANGE -> {
                    requireChangeAudit();
                    changeService.act(d.id(), "audit", new DocActionReq(d.version(), null));
                }
                default -> throw new IllegalArgumentException("钉钉里审不了 " + d.type());
            }
            operLogService.record(module(d.type()), "审核（钉钉）", target(d), null);
            return new Outcome(d, true, nextLevel(d));
        } catch (RuntimeException e) {
            operLogService.record(module(d.type()), "审核（钉钉）", target(d), e);
            return new Outcome(d, false, reason(e));
        }
    }

    /** 驳回一张，原因必填（调用方已经查过不是空的） */
    Outcome reject(PendingDoc d, String reason) {
        DocActionReq req = new DocActionReq(d.version(), reason);
        try {
            switch (d.type()) {
                case ORDER -> orderService.act(d.id(), "reject", req);
                case PURCHASE_ORDER -> purchaseService.act(d.id(), "reject", req);
                case PRODUCTION_ORDER -> productionService.act(d.id(), "reject", req);
                case ORDER_CHANGE -> {
                    requireChangeAudit();
                    changeService.act(d.id(), "reject", req);
                }
                default -> throw new IllegalArgumentException("钉钉里驳回不了 " + d.type());
            }
            operLogService.record(module(d.type()), "驳回（钉钉）", target(d), null);
            return new Outcome(d, true, null);
        } catch (RuntimeException e) {
            operLogService.record(module(d.type()), "驳回（钉钉）", target(d), e);
            return new Outcome(d, false, reason(e));
        }
    }

    /** 操作日志的模块名：和网页上这几种单据审核接口的 @OperLog 一样 */
    static String module(BizType type) {
        return switch (type) {
            case ORDER -> "需求订单";
            case PURCHASE_ORDER -> "采购单";
            case PRODUCTION_ORDER -> "生产单";
            case ORDER_CHANGE -> "订单变更单";
            default -> type.getLabel();
        };
    }

    /** 操作日志里记是哪张单（管理员看的，不发给用户） */
    private static String target(PendingDoc d) {
        return "dingtalk://" + d.type().name() + "/" + d.id();
    }

    /** 多级审批：这一级过了、还要下一级的，说等谁 */
    private String nextLevel(PendingDoc d) {
        if (!approvalService.supports(d.type())) {
            return null;
        }
        try {
            ApprovalView v = approvalService.view(d.type(), d.id());
            return v == null || v.waitingFor() == null ? null : "这一级过了，等" + v.waitingFor();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 变更单的审核、驳回接口要审核权限（@PreAuthorize），这里照着拦 */
    private static void requireChangeAudit() {
        if (!LoginUser.hasAuthority(CHANGE_AUDIT)) {
            throw new BizException(403, "没有审订单变更单的权限");
        }
    }

    /** 给人看的原因：业务报错用原话；版本对不上说清楚怎么办；别的不说细节（日志里有） */
    static String reason(RuntimeException e) {
        if (e instanceof BizException b) {
            if (b.getCode() == ErrorCodes.STATE_CHANGED) {
                return "变了（被别人审过、撤回或改过），回「待审」重新看";
            }
            return b.getMessage();
        }
        if (e instanceof AccessDeniedException) {
            return "没有权限";
        }
        log.warn("dingtalk_robot_audit_failed", e);
        return "没办成，稍后再试或者到系统里审";
    }

    // ---- 查询和一行摘要 ----

    private static OrderQuery orderQuery(String no, int size) {
        OrderQuery q = new OrderQuery();
        q.setAuditForMe(true);
        q.setStatus(List.of(DocStatus.PENDING));
        q.setKeyword(no);
        q.setSize(size);
        return q;
    }

    private static PurchaseQuery purchaseQuery(String no, int size) {
        PurchaseQuery q = new PurchaseQuery();
        q.setAuditForMe(true);
        q.setStatus(List.of(DocStatus.PENDING));
        q.setKeyword(no);
        q.setSize(size);
        return q;
    }

    private static ProductionQuery productionQuery(String kind, String no, int size) {
        ProductionQuery q = new ProductionQuery();
        q.setKind(kind);
        q.setAuditForMe(true);
        q.setStatus(List.of(DocStatus.PENDING));
        q.setKeyword(no);
        q.setSize(size);
        return q;
    }

    private static OrderChangeQuery changeQuery(String no, int size) {
        OrderChangeQuery q = new OrderChangeQuery();
        q.setAuditForMe(true);
        q.setStatus(List.of(DocStatus.PENDING));
        q.setKeyword(no);
        q.setSize(size);
        return q;
    }

    static PendingDoc order(OrderRowVO o) {
        LocalDate commit = o.getCommitDate() != null ? o.getCommitDate() : o.getRequiredDate();
        String styles = codes(o.getStyles().stream().map(OrderStyleRef::styleCode).toList());
        String summary = dot(styles, qty(o.getTotalQty()), commit == null ? null : "承诺交期 " + MD.format(commit));
        return new PendingDoc(BizType.ORDER, null, o.getId(), BizType.ORDER.label(null), o.getNo(), summary, o.getVersion(), commit);
    }

    static PendingDoc purchase(PurchaseRowVO p) {
        String summary = dot(p.getSupplierName(), p.getItemCount() + " 种料",
                p.getDeliveryDate() == null ? null : "交期 " + MD.format(p.getDeliveryDate()));
        return new PendingDoc(BizType.PURCHASE_ORDER, null, p.getId(), BizType.PURCHASE_ORDER.label(null), p.getNo(), summary,
                p.getVersion(), null);
    }

    static PendingDoc production(ProductionRowVO p) {
        String summary = dot(p.getFactoryShortName(), p.getStyleCode(), qty(p.getTotalQty()),
                p.getDueDate() == null ? null : "交期 " + MD.format(p.getDueDate()));
        return new PendingDoc(BizType.PRODUCTION_ORDER, p.getKind(), p.getId(), BizType.PRODUCTION_ORDER.label(p.getKind()), p.getNo(),
                summary, p.getVersion(), null);
    }

    static PendingDoc change(OrderChangeRowVO c) {
        String types = c.getChangeTypes().stream().map(ChangeType::getLabel).collect(Collectors.joining("、"));
        return new PendingDoc(BizType.ORDER_CHANGE, null, c.getId(), BizType.ORDER_CHANGE.label(null), c.getNo(),
                dot(c.getOrderNo(), types.isEmpty() ? null : "改" + types), c.getVersion(), null);
    }

    private static String qty(Integer n) {
        return n == null ? null : n + " 件";
    }

    /** 款号最多写 2 个，多的写"等 N 款" */
    private static String codes(List<String> codes) {
        List<String> c = codes.stream().filter(Objects::nonNull).distinct().toList();
        if (c.isEmpty()) {
            return null;
        }
        return c.size() <= 2 ? String.join("、", c) : String.join("、", c.subList(0, 2)) + " 等 " + c.size() + " 款";
    }

    private static String dot(String... parts) {
        return Stream.of(parts).filter(p -> p != null && !p.isBlank()).collect(Collectors.joining(" · "));
    }

    /** 排序：有创建时间的按时间，没有的按单号（单号带日期），两种混排时都换成字符串比 */
    private record Ranked(PendingDoc doc, OffsetDateTime createTime) {
        String sortKey() {
            // 没有创建时间的排最后（"!" 比数字小），按单号（单号带日期）
            return createTime != null ? createTime.toInstant().toString() : "!" + doc.no();
        }
    }
}
