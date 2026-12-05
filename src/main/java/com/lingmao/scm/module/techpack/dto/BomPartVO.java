package com.lingmao.scm.module.techpack.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

/** 基础资料中的 BOM 部位，含停用项。 */
@Data
@AllArgsConstructor
public class BomPartVO {
    /** 存储值，创建后不能改。 */
    private String value;
    /** 显示名称。 */
    private String label;
    /** 排序，越小越靠前。 */
    private Integer sort;
    /** 1 启用，0 停用。 */
    private Integer status;
    /** 是否内置项。 */
    private Boolean builtin;
}
