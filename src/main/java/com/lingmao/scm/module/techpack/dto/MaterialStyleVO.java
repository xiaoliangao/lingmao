package com.lingmao.scm.module.techpack.dto;

import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.style.entity.StyleStatus;
import com.lingmao.scm.module.techpack.entity.PackStatus;
import lombok.Data;

/** 物料引用的一行：同一款式的生效版、草稿分别列出，total 按款式与资料包版本计数。 */
@Data
public class MaterialStyleVO {
    private Long styleId;
    private String styleCode;
    private String styleName;
    private StyleStatus styleStatus;
    /** 款式主图，签名地址；没有图片时为 null。 */
    private AttachmentVO image;
    private Long packId;
    private Integer packVersion;
    /** DRAFT 草稿 / EFFECTIVE 已生效；已作废版本不列。 */
    private PackStatus packStatus;
    /** 引用该物料或其任一 SKU 的 BOM 行数，同一行多个 SKU 只计一次。 */
    private Integer usedRows;
}
