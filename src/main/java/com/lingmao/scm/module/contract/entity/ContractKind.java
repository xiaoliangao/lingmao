package com.lingmao.scm.module.contract.entity;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 模板适用哪种单据（RFC 020）：采购合同 / 加工合同（外发加工单、成品采购单共用） */
@Getter
@RequiredArgsConstructor
public enum ContractKind {
    PURCHASE("采购合同"),
    PRODUCTION("加工合同");

    private final String label;
}
