package com.lingmao.scm.module.settle.dto;

import com.lingmao.scm.common.page.PageQuery;
import jakarta.validation.constraints.Pattern;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 待对账 */
@Data
@EqualsAndHashCode(callSuper = true)
public class PendingStatementQuery extends PageQuery {
    /** 主体 */
    private Long companyId;
    /** 供应商或加工厂 */
    private Long partnerId;
    /** 待对账月份，格式 yyyy-MM；不传查全部月份 */
    @Pattern(regexp = "(?!0000)[0-9]{4}-(0[1-9]|1[0-2])", message = "月份请按 yyyy-MM 填写，例如 2026-10")
    private String month;
}
