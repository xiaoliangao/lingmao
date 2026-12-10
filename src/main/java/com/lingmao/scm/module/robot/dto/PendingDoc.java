package com.lingmao.scm.module.robot.dto;

import com.lingmao.scm.module.biz.entity.BizType;

import java.time.LocalDate;

/**
 * 钉钉里列出来等我审的一张单（RFC 035 §3.3）：审的时候照这里的版本号审，中间变了就不审。
 *
 * @param type       单据类型
 * @param kind       生产单的 OUTSOURCE / BUY；别的是 null
 * @param id         单据 id
 * @param label      种类：需求订单、采购单、外发加工单……
 * @param no         单号
 * @param summary    一行摘要（款号、供应商、件数、交期……），不含种类和单号
 * @param version    列出来时的版本号
 * @param commitDate 需求订单审核用的承诺交期（单上有的用单上的，没有用要求交期）；别的单是 null
 */
public record PendingDoc(BizType type, String kind, long id, String label, String no, String summary, int version, LocalDate commitDate) {

    /** 种类 + 单号 */
    public String title() {
        return label + " " + no;
    }
}
