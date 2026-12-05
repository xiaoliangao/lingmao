package com.lingmao.scm.module.techpack.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.AllArgsConstructor;
import lombok.Data;

import java.time.OffsetDateTime;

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
    /** 添加人昵称；无添加人或内置项为 null（系统），停用、删除的用户也返回昵称。 */
    private String createByName;
    /** 添加时间，按东八区输出的 ISO 8601 时间。 */
    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ssXXX", timezone = "Asia/Shanghai")
    private OffsetDateTime createTime;
}
