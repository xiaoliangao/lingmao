package com.lingmao.scm.module.basic.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/** 加 SKU 时的一个规格：规格原样保留；默认规格码去空白，按 *、× 及数字尺寸之间的 x/X 分段去末尾单位，以 X 连接并大写（40cm×50cm → 40X50，XL 不变）。 */
@Data
public class SkuSpecReq {

    @Size(max = 64, message = "规格最长 64 个字")
    private String spec;

    @Size(max = 16, message = "规格码最长 16 位")
    private String specCode;
}
