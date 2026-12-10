package com.lingmao.scm.module.techpack.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** 保存时尺寸表的一行（前端 SizeChartRow，docs/api/01 §3.17.1）。格式由后端逐条查，出错 1000 说是哪个部位 */
@Data
public class SizeChartRowForm {
    /** 部位，去掉首尾空白后 1–32 个字；一张表里不重复（不分大小写、全角半角） */
    private String part;
    /** 公差往上（0–99.99，两位小数）；只给一边按另一边 0 */
    private BigDecimal tolPlus;
    /** 公差往下（0–99.99，存正数） */
    private BigDecimal tolMinus;
    /** 测量方法，最多 100 字 */
    private String method;
    /** 尺码 → 数（0 < x < 1000，最多两位小数）或 "/"。码要在款式的尺码组里，不在的 1000 列出来 */
    @Size(max = 100, message = "一个部位最多 100 个码")
    private Map<String, Object> values;
    /** 拆开过的码；不在 values 里的丢掉、不报错 */
    private List<String> splits;
}
