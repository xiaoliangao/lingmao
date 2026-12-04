package com.lingmao.scm.module.techpack.dto;

import com.lingmao.scm.module.biz.dto.AttachmentReq;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 按页排序的照片、PDF 原件。 */
public record BomRecognizeReq(@NotEmpty(message = "传照片或 PDF") @Size(max = 10, message = "一次最多 10 个文件")
                              List<@NotNull(message = "原件不能为空") @Valid AttachmentReq> files) {}
