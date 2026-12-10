package com.lingmao.scm.module.techpack.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 尺寸表的一行：一个部位（前端 SizeChartRow，docs/api/01 §3.17.1） */
@Data
public class SizeChartRowVO {
    /** 部位，1–32 个字，一张表里不重复 */
    private String part;
    /** 公差往上多少（正数，cm）；上下一样两个数相同；没写两个都是 null */
    private BigDecimal tolPlus;
    /** 公差往下多少（存正数，cm） */
    private BigDecimal tolMinus;
    /** 测量方法，最多 100 字 */
    private String method;
    /** 尺码 → 数（cm，最多两位小数）或 "/"（这个码没有这个部位）。没填的码不出现；按尺码组的顺序 */
    private Map<String, Object> values = new LinkedHashMap<>();
    /** 拆开过的码：和尺码组里前一个码数一样也不合成一格（RFC 033 §3.5） */
    private List<String> splits = new ArrayList<>();
}
