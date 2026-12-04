package com.lingmao.scm.module.style.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import lombok.Data;

import java.math.BigDecimal;

/** SKU 的七种价格，元/件。 */
@Data
public class SkuPrices {
    /** 吊牌价。 */
    @DecimalMin(value = "0", message = "吊牌价不能是负数")
    @Digits(integer = 12, fraction = 2, message = "吊牌价最多 12 位整数和 2 位小数")
    private BigDecimal tagPrice;

    /** 标价。 */
    @DecimalMin(value = "0", message = "标价不能是负数")
    @Digits(integer = 12, fraction = 2, message = "标价最多 12 位整数和 2 位小数")
    private BigDecimal listPrice;

    /** 成本价。 */
    private BigDecimal costPrice;

    /** 代理价。 */
    @DecimalMin(value = "0", message = "代理价不能是负数")
    @Digits(integer = 12, fraction = 2, message = "代理价最多 12 位整数和 2 位小数")
    private BigDecimal agentPrice;

    /** 裸价。 */
    @DecimalMin(value = "0", message = "裸价不能是负数")
    @Digits(integer = 12, fraction = 2, message = "裸价最多 12 位整数和 2 位小数")
    private BigDecimal barePrice;

    /** 基础售价。 */
    @DecimalMin(value = "0", message = "基础售价不能是负数")
    @Digits(integer = 12, fraction = 2, message = "基础售价最多 12 位整数和 2 位小数")
    private BigDecimal baseSalePrice;

    /** 指导价。 */
    @DecimalMin(value = "0", message = "指导价不能是负数")
    @Digits(integer = 12, fraction = 2, message = "指导价最多 12 位整数和 2 位小数")
    private BigDecimal guidePrice;
}
