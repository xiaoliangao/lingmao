package com.lingmao.scm.module.style.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** 款式一步换尺码组（POST /api/styles/{id}/switch-size-group，docs/api/01 §3.17.6） */
@Data
public class SwitchSizeGroupReq {
    /** 换成哪个尺码组；要是启用的、和现在的不一样 */
    @NotNull(message = "请选尺码组")
    private Long sizeGroupId;
}
