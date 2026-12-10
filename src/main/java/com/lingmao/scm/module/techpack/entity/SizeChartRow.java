package com.lingmao.scm.module.techpack.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/** 尺寸表的一个部位（tp_size_chart_row，数据库设计 §9.12，RFC 033 §8）。格子在 tp_size_chart_value */
@Data
@TableName("tp_size_chart_row")
public class SizeChartRow {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long techPackId;

    /** 排的顺序，从 1 起 */
    private Integer seq;

    /** 部位，1–32 个字，一张表里不重复 */
    private String partName;

    /** 公差往上、往下（都是正数）；没写两个都是 null */
    private BigDecimal tolPlus;
    private BigDecimal tolMinus;

    private String measureMethod;
}
