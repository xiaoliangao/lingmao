package com.lingmao.scm.module.techpack.entity;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 尺寸表的一格（tp_size_chart_value）：一个部位一个码。没填就没有这一行；na = 写的是"/"（这个码没有这个部位），这时 value 是 null。
 * splitBefore = 页面上拆开过，和尺码组里前一个码数一样也不合成一格（RFC 033 §3.5）。主键是 (row_id, size_code)，读写走 SizeChartValueMapper 的 SQL
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SizeChartValue {

    private Long rowId;

    private String sizeCode;

    private BigDecimal value;

    private Boolean na;

    private Boolean splitBefore;
}
