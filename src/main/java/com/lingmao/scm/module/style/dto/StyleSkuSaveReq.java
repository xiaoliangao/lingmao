package com.lingmao.scm.module.style.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;


/** 改一个 SKU（PUT 整体覆盖）：条码有值时全表唯一，缺省价格清空；没有成本权限时保留原成本 */
@Data
@lombok.EqualsAndHashCode(callSuper = true)
public class StyleSkuSaveReq extends SkuPrices {

    @Size(max = 32, message = "条码最长 32 位")
    @Pattern(regexp = "^\\S*$", message = "条码里不能有空格")
    private String barcode;

}
