package com.lingmao.scm.module.basic.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.lingmao.scm.module.biz.dto.AttachmentVO;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/** 从物料库挑选的一行，附这个物料全部启用的 SKU。 */
@Data
public class MaterialGroupPickRow {
    /** 物料 id。 */
    private Long materialId;
    /** 物料编码。 */
    private String code;
    /** 物料名称。 */
    private String name;
    /** 末级分类名称。 */
    private String categoryName;
    /** 物料类型字典值。 */
    private String materialType;
    /** 库存单位。 */
    private String unit;
    /** 默认供应商 id。 */
    private Long defaultSupplierId;
    /** 默认供应商简称。 */
    private String defaultSupplierName;
    /** 物料的参考单价，需看成本权限。 */
    private BigDecimal refPrice;
    /** 物料主图。 */
    private AttachmentVO image;
    /** 本物料的启用 SKU，按 SKU 码排序。 */
    private List<Sku> skus;

    public record Sku(@JsonIgnore Long materialId, Long id, String code, Long colorId, String colorCode,
                      String colorName, String colorHex, String spec, int status) {}
}
