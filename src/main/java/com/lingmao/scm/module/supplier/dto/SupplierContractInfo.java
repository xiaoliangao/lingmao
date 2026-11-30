package com.lingmao.scm.module.supplier.dto;

/**
 * 出合同要的供应商资料（RFC 020 §3）：乙方的全称、信用代码、地址、联系人、开户行、账号。
 * 账号是全的，不按银行权限遮：合同要发给对方签（页面上显示时由合同那边遮）
 */
public record SupplierContractInfo(SupplierRef ref, String creditCode, String address, String bankName, String bankAccount) {
}
