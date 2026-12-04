package com.lingmao.scm.module.techpack.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.lingmao.scm.common.llm.OcrFile;
import com.lingmao.scm.common.llm.OcrTable;
import com.lingmao.scm.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * BOM 识别（RFC 023 §3）：一次识别一行。认出的表、人核对后的表都留着
 */
@Data
@TableName(value = "tp_ocr_task", autoResultMap = true)
public class BomOcrTask {

    public static final String DONE = "DONE";
    public static final String FAILED = "FAILED";
    public static final String CONFIRMED = "CONFIRMED";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long packId;

    /** 原件，地址不带签名 */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private List<OcrFile> files;

    private Integer pages;

    private String model;

    /** DONE / FAILED / CONFIRMED */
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

    private OffsetDateTime confirmTime;
}
