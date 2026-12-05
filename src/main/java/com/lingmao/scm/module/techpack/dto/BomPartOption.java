package com.lingmao.scm.module.techpack.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

/** 新增部位返回的下拉选项。 */
@Data
@AllArgsConstructor
public class BomPartOption {
    /** 自动生成、创建后不变的存储值。 */
    private String value;
    /** 部位显示名称。 */
    private String label;
}
