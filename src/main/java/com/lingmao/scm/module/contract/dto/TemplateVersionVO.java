package com.lingmao.scm.module.contract.dto;

import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

/** 模板的一个版本（RFC 020） */
@Data
public class TemplateVersionVO {
    private Long id;
    private Integer versionNo;
    private String fileName;
    /** 带签名 */
    private String fileUrl;
    private List<String> placeholders;
    /** 1 在用 0 停用（有了新版本） */
    private Integer status;
    /** 这一版改了什么 */
    private String remark;
    private Long createBy;
    private String createByName;
    private OffsetDateTime createTime;
    /** 用这一版出过几份合同 */
    private int usedCount;
}
