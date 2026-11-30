package com.lingmao.scm.module.contract.dto;

import com.lingmao.scm.module.contract.entity.ContractSource;
import com.lingmao.scm.module.contract.entity.ContractStatus;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/** 合同列表的一行 */
@Data
public class ContractRowVO {
    private Long id;
    private String no;
    private ContractSource sourceType;
    private Long sourceId;
    private String sourceNo;
    private Long supplierId;
    private String supplierName;
    private Long companyId;
    private String companyName;
    private Long templateId;
    private String templateName;
    private Integer templateVersionNo;
    private LocalDate signDate;
    /** 金额；没有对应价格权限的是 null（采购合同看 techpack:cost:query，加工合同看 production:price:query） */
    private BigDecimal amount;
    private ContractStatus status;
    private LocalDate signedDate;
    private Long createBy;
    private String createByName;
    private OffsetDateTime createTime;
}
