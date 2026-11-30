package com.lingmao.scm.module.contract.dto;

import com.lingmao.scm.common.page.PageQuery;
import com.lingmao.scm.module.contract.entity.ContractSource;
import com.lingmao.scm.module.contract.entity.ContractStatus;
import lombok.Data;
import lombok.EqualsAndHashCode;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.util.List;

/** 合同列表（docs/api/11 §2.1） */
@Data
@EqualsAndHashCode(callSuper = true)
public class ContractQuery extends PageQuery {
    /** 状态，几个一起查；不传是全部（含已作废） */
    private List<ContractStatus> status;
    /** 来源单据：PURCHASE_ORDER 采购合同 / PRODUCTION_ORDER 加工合同 */
    private ContractSource sourceType;
    /** 乙方（供应商、加工厂） */
    private Long supplierId;
    /** 签订日期 ≥ */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate dateFrom;
    /** 签订日期 ≤ */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate dateTo;
    /** 合同编号、来源单号、供应商的编码、名称、简称（包含） */
    private String keyword;
    /** true = 只看我生成的 */
    private boolean mine;
}
