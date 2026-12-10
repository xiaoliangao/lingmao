package com.lingmao.scm.module.techpack.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 保存时工艺说明的一段（本款填的、本款改过的） */
@Data
public class CraftTextForm {
    /** 段，CraftSection 的名字（CUT、SEW、DETAIL……）；同一段发两次 400 */
    @NotBlank(message = "工艺说明要说是哪一段")
    private String section;
    /** 文字，最多 4000 字。和现在的公司标准一字不差（去掉首尾空白、换行统一后比）的当成用标准、不存；空的：有标准的段当成用标准，本款填的段不存 */
    @Size(max = 4000, message = "工艺说明一段最多 4000 字")
    private String content;
}
