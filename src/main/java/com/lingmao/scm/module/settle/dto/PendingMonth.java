package com.lingmao.scm.module.settle.dto;

/** 有待对账单据的月份（yyyy-MM）和该月的组数（主体 × 供应商）。 */
public record PendingMonth(String month, int groups) {
}
