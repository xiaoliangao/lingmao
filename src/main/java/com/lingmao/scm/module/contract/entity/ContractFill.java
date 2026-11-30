package com.lingmao.scm.module.contract.entity;

import java.util.List;
import java.util.Map;

/**
 * 生成那一刻每个占位符填的值和明细表（ctr_contract.fill_values），详情、预览照它显示，Excel 照它写。
 *
 * @param values 占位符 → 填进去的文字（取不到的是空串）
 * @param detail {{明细}} 展开的表
 */
public record ContractFill(Map<String, String> values, Table detail) {

    /**
     * 明细表：表头、每行、合计行（和表头一样长，空的是空串）。
     *
     * @param formats 每列的数字格式（如 #,##0.00）；null = 文字列。数字列在 Excel 里写成数字、靠右
     */
    public record Table(List<String> headers, List<String> formats, List<List<String>> rows, List<String> total) {
    }
}
