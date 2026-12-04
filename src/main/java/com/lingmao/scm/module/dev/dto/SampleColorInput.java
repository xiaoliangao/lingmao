package com.lingmao.scm.module.dev.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 样衣自己的颜色名；留空时跟随基础资料。 */
public record SampleColorInput(@NotNull(message = "请选择颜色") Long colorId,
                               @Size(max = 50, message = "样衣颜色名最多 50 个字") String name) {}
