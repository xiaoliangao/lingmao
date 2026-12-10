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
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 钉钉"待你审核"（RFC 035 §3.5）：需求订单、采购单、生产单提交了、多级审批过了一级，变更单提交了，
 * 告诉这一级能审的人。业务事务提交以后算（{@link DocLoggedEvent}），在新事务里入队；出什么错都只记日志，不影响提交本身。
 * <p>
 * 候选人：多级审批的这一级（有审核权限的人 / 规则上的角色、人），变更单是有变更单审核权限的人；去掉刚操作的人。
 * 再以每个候选人的身份查一遍"待我审核"（和网页同一个查询）：数据范围、品类线外的、自己建的，查不到就不发
 */
@Slf4j
@Component
class PendingNotifier {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final NotifyService notifyService;
    private final ApprovalService approvalService;
    private final PermissionService permissionService;
    private final ReferenceService referenceService;
    private final UserService userService;
    private final DingTalkRobotService robotSettings;
    private final RunAs runAs;
    private final RobotAudits audits;
    private final Clock clock;
    private final TransactionTemplate tx;

    PendingNotifier(NotifyService notifyService, ApprovalService approvalService, PermissionService permissionService,
                    ReferenceService referenceService, UserService userService, DingTalkRobotService robotSettings, RunAs runAs,
                    RobotAudits audits, Clock clock, PlatformTransactionManager transactionManager) {
        this.notifyService = notifyService;
        this.approvalService = approvalService;
        this.permissionService = permissionService;
        this.referenceService = referenceService;
        this.userService = userService;
        this.robotSettings = robotSettings;
        this.runAs = runAs;
        this.audits = audits;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 提交了（到待审核），或者多级审批中间一级审过（没改状态） */
    static boolean entersLevel(DocLoggedEvent e, boolean multiLevel) {
        return ("submit".equals(e.action()) && "PENDING".equals(e.toStatus()))
                || (multiLevel && "audit".equals(e.action()) && e.toStatus() == null);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onLogged(DocLoggedEvent e) {
        try {
            if (!RobotAudits.TYPES.contains(e.type()) || !entersLevel(e, approvalService.supports(e.type()))
                    || !notifyService.enabled(NotifyEvent.AUDIT_PENDING)) {
                return;
            }
            tx.executeWithoutResult(s -> notifyLevel(e));
        } catch (RuntimeException ex) {
            // 提交已经成功了：通知没发出去只记日志，不能让提交的人看到报错
            log.warn("dingtalk_pending_notify_failed type={} docId={}", e.type(), e.docId(), ex);
        }
    }

    void notifyLevel(DocLoggedEvent e) {
        DocRef ref = referenceService.describe(e.type(), List.of(e.docId())).get(e.docId());
        if (ref == null || ref.no() == null) {
            return;
        }
        List<Long> candidates = e.type() == BizType.ORDER_CHANGE
                ? permissionService.userIdsWithPermission(RobotAudits.CHANGE_AUDIT)
                : approvalService.currentApproverCandidates(e.type(), e.docId());
        boolean submitted = "submit".equals(e.action());
        String who = e.operatorId() == null ? "" : userService.nicknames(List.of(e.operatorId())).getOrDefault(e.operatorId(), "");
        String when = TIME.format(LocalDateTime.now(clock));
        for (Long uid : candidates) {
            if (uid.equals(e.operatorId())) {
                continue;
            }
            PendingDoc doc;
            try {
                doc = runAs.call(uid, () -> audits.find(e.type(), ref.kind(), e.docId(), ref.no()));
            } catch (RunAs.Denied denied) {
                continue;
            }
            if (doc == null) {
                continue;
            }
            StringBuilder md = new StringBuilder("#### ").append(doc.title()).append(" 等你审\n\n");
            if (!doc.summary().isEmpty()) {
                md.append(doc.summary()).append("\n\n");
            }
            md.append(submitted ? "提交：" : "上一级审过：").append(who.isEmpty() ? "" : who + " ").append(when);
            if (robotSettings.enabled()) {
                md.append("\n\n和机器人私聊回「待审」可以直接批。");
            }
            notifyService.send(NotifyEvent.AUDIT_PENDING, uid, e.type().name() + ":" + e.docId() + ":" + e.logId() + ":" + uid,
                    doc.title() + " 等你审", md.toString(), path(e.type(), e.docId(), ref.kind()));
        }
    }

    /** 手机待办的单据页（和驳回消息一样） */
    static String path(BizType type, long docId, String kind) {
        return "/mobile-todo/" + docId + "?type=" + type.name() + (kind == null ? "" : "&kind=" + kind);
    }
}
