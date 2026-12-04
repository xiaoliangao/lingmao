package com.lingmao.scm.module.style.dto;

import java.math.BigDecimal;

/**
 * 款式的一个 SKU，按款色顺序、尺码顺序排列。
 * @param tagPrice 吊牌价
 * @param listPrice 标价
 * @param costPrice 成本价，没有看成本权限时为 null
 * @param agentPrice 代理价
 * @param barePrice 裸价
 * @param baseSalePrice 基础售价
 * @param guidePrice 指导价
 */
public record StyleSkuVO(Long id,
                         String code,
                         Long colorId,
                         String colorCode,
                         String colorName,
                         String colorHex,
                         String sizeCode,
                         String barcode,
                         BigDecimal tagPrice,
                         BigDecimal listPrice,
                         BigDecimal costPrice,
                         BigDecimal agentPrice,
                         BigDecimal barePrice,
                         BigDecimal baseSalePrice,
                         BigDecimal guidePrice,
                         Integer status) {
}
