package com.lingmao.scm.module.contract.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.lingmao.scm.common.entity.AuditEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 合同模板（RFC 020，数据库设计 §15.1）。种类、名称建了就不改；内容在版本里 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("ctr_template")
public class ContractTemplate extends AuditEntity {

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private ContractKind kind;

    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String name;

    /** 1 启用 0 停用 */
    private Integer status;

    private String remark;
}
