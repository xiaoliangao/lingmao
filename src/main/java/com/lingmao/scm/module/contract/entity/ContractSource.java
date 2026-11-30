package com.lingmao.scm.module.contract.entity;

import com.lingmao.scm.module.biz.entity.BizType;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 合同从哪种单据生成（RFC 020）：采购单用采购合同模板，生产单（外发加工单、成品采购单）用加工合同模板 */
@Getter
@RequiredArgsConstructor
public enum ContractSource {
    PURCHASE_ORDER(ContractKind.PURCHASE, BizType.PURCHASE_ORDER),
    PRODUCTION_ORDER(ContractKind.PRODUCTION, BizType.PRODUCTION_ORDER);

    private final ContractKind kind;
    private final BizType bizType;

    /** 源单的 BizType → 合同来源；别的类型返回 null */
    public static ContractSource of(BizType type) {
        for (ContractSource s : values()) {
            if (s.bizType == type) {
                return s;
            }
        }
        return null;
    }
}
