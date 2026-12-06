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
    /** 乐观锁版本，签回 / 批量作废时传 */
    private Integer version;
    /** 生成的 Excel，带签名；没有合同文件或无对应价格权限时为 null */
    private String fileUrl;
    /** 合同文件名，和详情一致；没有合同文件或无对应价格权限时为 null */
    private String fileName;
    private LocalDate signedDate;
    private Long createBy;
    private String createByName;
    private OffsetDateTime createTime;
}
