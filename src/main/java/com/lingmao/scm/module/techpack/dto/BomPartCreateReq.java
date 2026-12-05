package com.lingmao.scm.module.techpack.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 新增 BOM 部位。 */
@Data
public class BomPartCreateReq {
    /** 部位名称，去首尾空格后不能和任何启用、停用部位重名。 */
    @NotBlank(message = "请填部位名称")
    @Size(max = 64, message = "部位名称最多 64 个字")
    private String label;
    /** 排序；不传排最后。 */
    private Integer sort;
}
