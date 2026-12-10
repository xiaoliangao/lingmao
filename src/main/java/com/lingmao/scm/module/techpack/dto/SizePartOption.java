package com.lingmao.scm.module.techpack.dto;

import lombok.Data;

import java.math.BigDecimal;

/** 加部位的下拉：以前工艺单里用过的部位（GET /api/tech-packs/size-parts，前端 SizePartOption） */
@Data
public class SizePartOption {
    /** 部位名 */
    private String name;
    /** 最近一次用的测量方法 */
    private String method;
    /** 最近一次用的公差往上 */
    private BigDecimal tolPlus;
    /** 最近一次用的公差往下 */
    private BigDecimal tolMinus;
    /** 用过的款数，下拉按它倒排 */
    private Integer styleCount;
}
