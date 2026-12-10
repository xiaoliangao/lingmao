package com.lingmao.scm.module.techpack.entity;

import lombok.Data;

import java.time.OffsetDateTime;

/** 工艺单公司标准的一段（tp_craft_standard）：一段一行，部位工艺细则、洗唛位置、包装说明没有标准 */
@Data
public class CraftStandardText {

    private String section;

    private String content;

    private Long updateBy;

    private OffsetDateTime updateTime;
}
