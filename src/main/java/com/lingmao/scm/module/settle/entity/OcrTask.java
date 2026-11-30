package com.lingmao.scm.module.settle.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.lingmao.scm.common.mybatis.JsonbTypeHandler;
import com.lingmao.scm.module.settle.dto.OcrFile;
import com.lingmao.scm.module.settle.dto.OcrTable;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 对账单识别（V73，RFC 022 §4）：一次识别一行。认出的表、人核对后的表都留着；比对结果照旧存对账单上
 */
@Data
@TableName(value = "stl_ocr_task", autoResultMap = true)
public class OcrTask {

    public static final String DONE = "DONE";
    public static final String FAILED = "FAILED";
    public static final String COMPARED = "COMPARED";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long statementId;

    /** 原件，地址不带签名 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private List<OcrFile> files;

    private Integer pages;

    private String model;

    /** DONE / FAILED / COMPARED */
    private String status;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private OcrTable result;

    @TableField(typeHandler = JsonbTypeHandler.class)
    private OcrTable confirmed;

    private Integer editedCells;

    private String error;

    private Integer inputTokens;

    private Integer outputTokens;

    private Integer durationMs;

    private Long createBy;

    private OffsetDateTime createTime;

    private OffsetDateTime compareTime;
}
