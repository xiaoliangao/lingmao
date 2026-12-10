package com.lingmao.scm.module.system.dto;

/** 推到钉钉的消息种类（甲方 11-27 答 Q65 选了前两种，RFC 019 §4；后两种用户 12-10 要的，RFC 035 §3.5） */
public enum NotifyEvent {
    /** 单据被驳回：发给提交的人 */
    DOC_REJECTED("单据被驳回", "需求订单、采购单、生产单、变更单、供应商准入等被驳回时，发给提交的人"),
    /** 货期预警：每天 8:30 一条，发给生产单的跟单员、采购单的采购员 */
    DUE_WARNING("货期预警", "每天早上 8:30 一条：跟的生产单逾期、7 天内到期、节点延期，采购单到料逾期"),
    /** 轮到谁审：发给这一级能审的人 */
    AUDIT_PENDING("待你审核", "需求订单、采购单、生产单、变更单提交了、多级审批过了一级，发给这一级能审的人（数据范围外的、制单人不发）"),
    /** 最后一级审过：发给提交的人 */
    DOC_APPROVED("审核通过", "单据最后一级审过了，发给提交的人");

    private final String label;
    private final String description;

    NotifyEvent(String label, String description) {
        this.label = label;
        this.description = description;
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }
}
