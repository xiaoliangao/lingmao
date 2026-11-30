package com.lingmao.scm.module.contract.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.lingmao.scm.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

/** 合同模板版本（RFC 020，数据库设计 §15.2）：只插，新版本上来时旧版本 status 改 0 */
@Data
@TableName(value = "ctr_template_version", autoResultMap = true)
public class ContractTemplateVersion {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long templateId;

    private Integer versionNo;

    /** 不带签名的 /files/... */
    private String fileUrl;

    private String fileName;

    /** 上传时解析出的占位符 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private List<String> placeholders;

    /** 1 在用 0 停用 */
    private Integer status;

    private String remark;

    @TableField(fill = FieldFill.INSERT)
    private Long createBy;

    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createTime;
}
