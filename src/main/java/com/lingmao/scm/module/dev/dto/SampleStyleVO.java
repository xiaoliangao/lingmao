package com.lingmao.scm.module.dev.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.OffsetDateTime;

/** 样衣转出的一个款 */
@Data
public class SampleStyleVO {
    private Long styleId;
    private String code;
    private String name;
    /** 款式状态：DRAFT 草稿 / ENABLED 启用 / DISABLED 停用 */
    private String status;
    /** 谁、什么时候转的 */
    private String createByName;
    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ssXXX", timezone = "Asia/Shanghai")
    private OffsetDateTime createTime;
}
