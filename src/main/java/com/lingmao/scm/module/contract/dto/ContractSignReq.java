package com.lingmao.scm.module.contract.dto;

import com.lingmao.scm.module.biz.dto.AttachmentReq;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;
import java.util.List;

/** 上传签回件：整组替换；待签回的变已签回 */
@Data
public class ContractSignReq {
    /** 打开时拿到的版本号，对不上 → 1002 */
    @NotNull(message = "缺少 version，请刷新后再试")
    private Integer version;
    /** 双方盖章的签回件（PDF、图片），至少一份 */
    @NotEmpty(message = "请上传签回件")
    @Size(max = 20, message = "签回件最多 20 份")
    @Valid
    private List<AttachmentReq> files;
    /** 签回日期；不传是今天（已签回的不传就不改） */
    private LocalDate signedDate;
}
