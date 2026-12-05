package com.lingmao.scm.module.techpack.dto;

import com.lingmao.scm.common.page.PageQuery;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 物料用到的款式与资料包版本，分页查询。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class MaterialStyleQuery extends PageQuery {
    /** 款号、款名；支持款号包含及分隔符分开的多个款号精确匹配，款名包含完整关键字。 */
    private String keyword;
}
