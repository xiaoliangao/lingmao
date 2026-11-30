package com.lingmao.scm.module.contract.dto;

import com.lingmao.scm.module.contract.entity.ContractKind;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

/** 模板列表的一行：模板 + 在用的那一版（RFC 020） */
@Data
public class TemplateRowVO {
    private Long id;
    private ContractKind kind;
    private String name;
    /** 1 启用 0 停用 */
    private Integer status;
    private String remark;
    /** 在用的版本 */
    private Long versionId;
    private Integer versionNo;
    private String fileName;
    /** 在用版本的文件，带签名 */
    private String fileUrl;
    private List<String> placeholders;
    /** 在用版本是谁、什么时候传的 */
    private Long uploadBy;
    private String uploadByName;
    private OffsetDateTime uploadTime;
    /** 所有版本一共出过几份合同（作废的也算） */
    private int usedCount;
}
