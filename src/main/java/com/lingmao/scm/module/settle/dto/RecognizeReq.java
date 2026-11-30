package com.lingmao.scm.module.settle.dto;

import com.lingmao.scm.module.biz.dto.AttachmentReq;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 识别对方的对账单（照片、PDF，RFC 022 §4）：文件先走 /api/files 上传，这里传上传拿到的地址
 *
 * @param version 对账单的版本号（详情里的 version）
 * @param files   照片（JPG、PNG、WEBP）、PDF，按页的顺序；合起来最多 10 页
 */
public record RecognizeReq(
        @NotNull(message = "缺少版本号") Integer version,
        @NotEmpty(message = "传照片或 PDF") @Size(max = 10, message = "一次最多 10 个文件") List<@Valid AttachmentReq> files) {
}
