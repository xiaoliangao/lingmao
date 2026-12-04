package com.lingmao.scm.module.style.dto;

import com.lingmao.scm.module.biz.dto.AttachmentReq;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/** 替换指定款色的图片。 */
public record StyleColorImageReq(@Valid @NotNull(message = "请上传颜色图片") AttachmentReq file) {}
