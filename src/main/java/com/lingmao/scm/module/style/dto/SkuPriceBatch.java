package com.lingmao.scm.module.style.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 批量修改同款 SKU 的价格。
 * @param skuIds 要修改的 SKU id
 * @param prices 只改其中提供的价格，显式 null 表示清空
 */
public record SkuPriceBatch(@NotEmpty(message = "请选择 SKU") List<@NotNull(message = "请选择 SKU") Long> skuIds,
                            @NotNull(message = "请填写价格") Map<String, BigDecimal> prices) {}
