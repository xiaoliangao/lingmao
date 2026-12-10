package com.lingmao.scm.module.techpack.dto;

import lombok.Data;

import java.util.List;

/** 新草稿的尺寸表空着时，照同品类上一款带部位（GET /api/tech-packs/{id}/size-parts-suggest，前端 SizePartSuggest） */
@Data
public class SizePartSuggest {
    /** 那一款的款式 id */
    private Long styleId;
    /** 那一款的款号 */
    private String styleCode;
    /** 那一款的品类；本品类没有、往上一级找到的写上一级的名字 */
    private String categoryName;
    /** 只有部位、测量方法、公差；values、splits 是空的 */
    private List<SizeChartRowVO> rows;
}
