package com.lingmao.scm.module.contract.dto;

import com.lingmao.scm.module.contract.entity.ContractFill;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** 生成前的预览：填进去的值、明细表；problems 不空就不能生成（确认按钮灰掉） */
@Data
public class ContractPreviewVO {
    private Long templateId;
    private String templateName;
    private Integer templateVersionNo;
    private BigDecimal amount;
    /** 模板用到的占位符 → 值；合同编号显示"（确认后自动编号）"；乙方账号按银行权限遮 */
    private Map<String, String> values;
    private ContractFill.Table detail;
    /** 取不到值、留空待手填的占位符 */
    private List<String> missing;
    /** 不能生成的原因：单据没审核、供应商不是合作中、没填信用代码、已有有效合同 */
    private List<String> problems;
}
