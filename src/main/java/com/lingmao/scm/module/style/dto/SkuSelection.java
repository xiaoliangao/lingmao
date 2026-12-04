package com.lingmao.scm.module.style.dto;

import java.util.List;

/** 生成 SKU 的颜色和尺码，各自为空时选择该维度的全部。 */
public record SkuSelection(List<Long> colorIds, List<String> sizeCodes) {}
