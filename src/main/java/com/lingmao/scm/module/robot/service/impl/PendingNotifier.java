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
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 钉钉"待你审核"（RFC 035 §3.5）：需求订单、采购单、生产单提交了、多级审批过了一级，变更单提交了，
 * 告诉这一级能审的人。业务事务提交以后（{@link DocLoggedEvent}）交给一个后台线程算，不占提交那个请求的时间；
 * 出什么错都只记日志，不影响提交本身。
 * <p>
 * 候选人：多级审批的这一级（有审核权限的人 / 规则上的角色、人），变更单是有变更单审核权限的人；去掉刚操作的人、
 * 没对上钉钉里的人的（发了也是"找不到收件人"）。再以每个候选人的身份查一遍"待我审核"（和网页同一个查询）：
 * 数据范围、品类线外的、自己建的，查不到就不发。一个人出错不影响别人
 */
@Slf4j
@Component
class PendingNotifier {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    /** 排着没算的最多这么多（一次批量提交几百张时，多的不发，只记日志） */
    private static final int QUEUE = 500;

    private final NotifyService notifyService;
    private final ApprovalService approvalService;
    private final PermissionService permissionService;
    private final ReferenceService referenceService;
    private final UserService userService;
    private final DingTalkRobotService robotSettings;
    private final RunAs runAs;
    private final RobotAudits audits;
    private final Clock clock;
    /** 一个线程一张一张算：每个候选人要查一遍待我审核，一起算会占满数据库连接 */
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(QUEUE), Thread.ofPlatform().name("dingtalk-pending-notify").daemon().factory(),
            (task, pool) -> log.warn("dingtalk_pending_notify_dropped queue_full"));

    PendingNotifier(NotifyService notifyService, ApprovalService approvalService, PermissionService permissionService,
                    ReferenceService referenceService, UserService userService, DingTalkRobotService robotSettings, RunAs runAs,
                    RobotAudits audits, Clock clock) {
        this.notifyService = notifyService;
        this.approvalService = approvalService;
        this.permissionService = permissionService;
        this.referenceService = referenceService;
        this.userService = userService;
        this.robotSettings = robotSettings;
        this.runAs = runAs;
        this.audits = audits;
        this.clock = clock;
    }

    /** 提交到待审核，或者多级审批中间一级审过（没改状态） */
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
            // 后台线程里没有这个请求的事务：每次写发件箱各自一个事务（在 AFTER_COMMIT 里直接写，会加入已经提交完的事务、写不进去）
            worker.execute(() -> {
                try {
                    notifyLevel(e);
                } catch (RuntimeException ex) {
                    log.warn("dingtalk_pending_notify_failed type={} docId={}", e.type(), e.docId(), ex);
                }
            });
        } catch (RuntimeException ex) {
            // 提交已经成功了：通知没发出去只记日志，不能让提交的人看到报错
            log.warn("dingtalk_pending_notify_failed type={} docId={}", e.type(), e.docId(), ex);
        }
    }

    @PreDestroy
    void shutdown() throws InterruptedException {
        worker.shutdown();
        worker.awaitTermination(5, TimeUnit.SECONDS);
    }

    void notifyLevel(DocLoggedEvent e) {
        DocRef ref = referenceService.describe(e.type(), List.of(e.docId())).get(e.docId());
        if (ref == null || ref.no() == null) {
            return;
        }
        List<Long> candidates = e.type() == BizType.ORDER_CHANGE
                ? permissionService.userIdsWithPermission(RobotAudits.CHANGE_AUDIT)
                : approvalService.currentApproverCandidates(e.type(), e.docId());
        candidates = notifyService.onDingTalk(candidates.stream().filter(uid -> !uid.equals(e.operatorId())).distinct().toList());
        if (candidates.isEmpty()) {
            return;
        }
        boolean submitted = "submit".equals(e.action());
        String who = e.operatorId() == null ? "" : userService.nicknames(List.of(e.operatorId())).getOrDefault(e.operatorId(), "");
        String when = TIME.format(LocalDateTime.now(clock));
        boolean robot = robotSettings.enabled();
        for (Long uid : candidates) {
            try {
                notifyOne(e, ref, uid, submitted, who, when, robot);
            } catch (RunAs.Denied denied) {
                // 账号不能用（要改初始密码……）：不发
            } catch (RuntimeException ex) {
                log.warn("dingtalk_pending_notify_one_failed type={} docId={} userId={}", e.type(), e.docId(), uid, ex);
            }
        }
    }

    private void notifyOne(DocLoggedEvent e, DocRef ref, long uid, boolean submitted, String who, String when, boolean robot) {
        PendingDoc doc = runAs.call(uid, () -> audits.find(e.type(), ref.kind(), e.docId(), ref.no()));
        if (doc == null) {
            return;
        }
        StringBuilder md = new StringBuilder("#### ").append(doc.title()).append(" 等你审\n\n");
        if (!doc.summary().isEmpty()) {
            md.append(doc.summary()).append("\n\n");
        }
        md.append(submitted ? "提交：" : "上一级审过：").append(who.isEmpty() ? "" : who + " ").append(when);
        if (robot) {
            md.append("\n\n和机器人私聊回「待审」可以直接批。");
        }
        notifyService.send(NotifyEvent.AUDIT_PENDING, uid, e.type().name() + ":" + e.docId() + ":" + e.logId() + ":" + uid,
                doc.title() + " 等你审", md.toString(), path(e.type(), e.docId(), ref.kind()));
    }

    /** 手机待办的单据页（和驳回消息一样） */
    static String path(BizType type, long docId, String kind) {
        return "/mobile-todo/" + docId + "?type=" + type.name() + (kind == null ? "" : "&kind=" + kind);
    }
}
