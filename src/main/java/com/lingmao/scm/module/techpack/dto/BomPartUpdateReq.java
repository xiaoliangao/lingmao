package com.lingmao.scm.module.techpack.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 修改 BOM 部位。 */
@Data
public class BomPartUpdateReq {
    /** 新名称，去首尾空格后不能和其他部位重名。 */
    @NotBlank(message = "请填部位名称")
    @Size(max = 64, message = "部位名称最多 64 个字")
    private String label;
    /** 排序，越小越靠前，必填。 */
    @NotNull(message = "排序不能为空")
    private Integer sort;
}
