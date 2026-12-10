package com.lingmao.scm.module.biz.dto;

import com.lingmao.scm.module.biz.entity.BizType;

/**
 * 写了一条单据操作记录（RFC 035 §3.5）：在单据动作的事务里发出。别的域要在单据动作之后做事就听它，
 * 不在动作里调来调去（钉钉"待你审核"在事务提交后算：{@code @TransactionalEventListener}）。
 *
 * @param type       单据类型
 * @param docId      单据 id
 * @param action     动作：submit、audit、reject……
 * @param toStatus   改成了什么状态；中间一级审过（多级审批）、没改状态的是 null
 * @param operatorId 谁做的
 * @param logId      这条操作记录的 id（去重用）
 */
public record DocLoggedEvent(BizType type, long docId, String action, String toStatus, Long operatorId, Long logId) {
}
