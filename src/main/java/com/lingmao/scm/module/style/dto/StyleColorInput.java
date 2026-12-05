package com.lingmao.scm.module.style.dto;

import com.lingmao.scm.module.biz.dto.AttachmentReq;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/** 款式颜色及可选的图片；启用款式时每个启用的颜色仍须有图。 */
public record StyleColorInput(@NotNull(message = "请选择颜色") Long colorId,
                              @Valid AttachmentReq image) {}
