package com.lingmao.scm.module.style.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.List;

/** 追加到款式末尾的颜色及各自的图片。 */
public record StyleAddColorsReq(@NotEmpty(message = "请选择颜色") @Size(max = 100, message = "一次最多 100 个颜色")
                                List<@NotNull(message = "请选择颜色") @Valid StyleColorInput> colors) {}
