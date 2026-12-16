package com.lingmao.scm.module.settle.dto;

import lombok.Data;

/** 有待对账单据的月份，不分页 */
@Data
public class PendingMonthQuery {
    /** 主体 */
    private Long companyId;
    /** 供应商或加工厂 */
    private Long partnerId;
}
