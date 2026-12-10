package com.lingmao.scm.module.biz.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.lingmao.scm.module.biz.dto.DocRef;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.entity.DocLog;
import com.lingmao.scm.module.biz.mapper.DocLogMapper;
import com.lingmao.scm.module.biz.service.ReferenceService;
import com.lingmao.scm.module.system.dto.NotifyEvent;
import com.lingmao.scm.module.system.service.NotifyService;
import com.lingmao.scm.module.system.service.UserService;
import com.lingmao.scm.security.LoginUser;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 单据最后一级审过 → 钉钉告诉提交的人（用户 12-10 要的，RFC 035 §3.5）。和 {@link RejectNotifier} 一样在写操作记录的地方调，
 * 所以每种单据的审核（操作记录 audit、改成 APPROVED）都走到这里：需求订单、变更单、采购单、生产单、盘点单……
 * <p>
 * 发给这张单最近一次"提交"的人；没有提交这一步的（出入库单）、就是审的人自己，不发。和审核在同一个事务里入队
 */
@Component
@RequiredArgsConstructor
class ApprovedNotifier {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm");

    private final DocLogMapper docLogMapper;
    // 同 RejectNotifier：用到时再取，避免启动时绕成圈
    private final ObjectProvider<ReferenceService> referenceService;
    private final UserService userService;
    private final NotifyService notifyService;
    private final Clock clock;

    static boolean isApproved(String action, String toStatus) {
        return "audit".equals(action) && "APPROVED".equals(toStatus);
    }

    /** logId：这条审核记录的 id，去重用（反审核以后再审过是另一条消息） */
    void approved(BizType type, long docId, Long logId) {
        if (!notifyService.enabled(NotifyEvent.DOC_APPROVED)) {
            return;
        }
        DocLog submit = docLogMapper.selectOne(new LambdaQueryWrapper<DocLog>()
                .eq(DocLog::getDocType, type).eq(DocLog::getDocId, docId).eq(DocLog::getAction, "submit")
                .orderByDesc(DocLog::getId).last("LIMIT 1"), false);
        Long to = submit == null ? null : submit.getOperatorId();
        Long me = LoginUser.currentUserId();
        if (to == null || to.equals(me)) {
            return;
        }
        DocRef ref = referenceService.getObject().describe(type, List.of(docId)).get(docId);
        String label = ref != null && ref.typeLabel() != null ? ref.typeLabel() : type.label(null);
        String no = ref != null && ref.no() != null ? " " + ref.no() : "";
        String who = me == null ? null : userService.nicknames(List.of(me)).get(me);
        // 带上时间：钉钉同一天给同一个人的内容一样的消息只送一条
        String md = "#### " + label + no + " 审核通过\n\n审核：" + (who == null ? "" : who + " ") + TIME.format(LocalDateTime.now(clock));
        notifyService.send(NotifyEvent.DOC_APPROVED, to, type.name() + ":" + docId + ":" + logId, label + "审核通过", md,
                RejectNotifier.path(type, docId, ref));
    }
}
