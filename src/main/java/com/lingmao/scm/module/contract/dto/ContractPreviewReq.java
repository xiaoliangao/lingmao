package com.lingmao.scm.module.contract.dto;

import com.lingmao.scm.module.contract.entity.ContractSource;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDate;

/** 预览、生成合同 */
@Data
public class ContractPreviewReq {
    /** PURCHASE_ORDER 采购单 / PRODUCTION_ORDER 生产单（外发加工单、成品采购单） */
    @NotNull(message = "缺少来源单据类型")
    private ContractSource sourceType;
    /** 来源单据 id */
    @NotNull(message = "缺少来源单据")
    private Long sourceId;
    /** 模板 id（用它在用的那一版） */
    @NotNull(message = "请选模板")
    private Long templateId;
    /** 签订日期；不传是今天 */
    private LocalDate signDate;
}
