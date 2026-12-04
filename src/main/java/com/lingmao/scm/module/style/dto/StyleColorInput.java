package com.lingmao.scm.module.style.dto;

import com.lingmao.scm.module.biz.dto.AttachmentReq;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/** 款式颜色及必填的图片。 */
public record StyleColorInput(@NotNull(message = "请选择颜色") Long colorId,
                              @NotNull(message = "请上传颜色图片") @Valid AttachmentReq image) {}
