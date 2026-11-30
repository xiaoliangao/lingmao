package com.lingmao.scm.module.contract.dto;

import com.lingmao.scm.module.contract.entity.ContractKind;
import lombok.Data;

/** 模板列表（不分页，模板就几份） */
@Data
public class TemplateQuery {
    /** 采购合同 / 加工合同；不传是全部 */
    private ContractKind kind;
    /** true = 只要启用的（生成合同时选模板用） */
    private boolean enabledOnly;
}
