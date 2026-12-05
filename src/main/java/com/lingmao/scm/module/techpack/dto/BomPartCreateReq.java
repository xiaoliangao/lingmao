package com.lingmao.scm.module.techpack.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 新增 BOM 部位。
 * @param label 部位名称，去首尾空格后不能和任何启用、停用部位重名
 * @param sort 排序；不传排最后
 */
public record BomPartCreateReq(
        @NotBlank(message = "请填部位名称") @Size(max = 64, message = "部位名称最多 64 个字") String label,
        Integer sort) { }
