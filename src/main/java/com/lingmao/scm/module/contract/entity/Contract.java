package com.lingmao.scm.module.contract.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.lingmao.scm.common.entity.AuditEntity;
import com.lingmao.scm.common.mybatis.JsonbTypeHandler;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/** 合同（RFC 020，数据库设计 §15.3）。生成后正文不再变：除了状态、签回、作废的列，都只插不改（NEVER） */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "ctr_contract", autoResultMap = true)
public class Contract extends AuditEntity {

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String no;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private Long companyId;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private ContractSource sourceType;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private Long sourceId;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String sourceNo;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private Long supplierId;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private Long templateVersionId;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private LocalDate signDate;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private BigDecimal amount;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String fileUrl;

    @TableField(typeHandler = JsonbTypeHandler.class, updateStrategy = FieldStrategy.NEVER)
    private ContractFill fillValues;

    /** 留空的占位符，顿号隔开 */
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String missing;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private ContractStatus status;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private LocalDate signedDate;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private Long signedBy;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String voidReason;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private Long voidBy;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ssXXX", timezone = "Asia/Shanghai")
    private OffsetDateTime voidTime;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private Integer version;
}
