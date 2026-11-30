package com.lingmao.scm.module.contract.entity;

/** 合同状态（RFC 020 §5）：待签回 → 已签回；待签回、已签回都能作废 */
public enum ContractStatus {
    WAIT_SIGN, SIGNED, VOIDED
}
