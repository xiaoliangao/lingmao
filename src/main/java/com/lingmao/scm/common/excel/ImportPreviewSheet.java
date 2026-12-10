package com.lingmao.scm.common.excel;

import java.util.List;

/**
 * 预览里认出来的一张表（RFC 034，前端类型 ImportPreviewSheet）。
 *
 * @param name        这张表在这个导入里叫什么（物料信息、物料信息SKU……）；一张表的导入是 null
 * @param sourceSheet 认的是文件里哪一页；可有可无的表文件里没有时是 null
 * @param otherSheets 文件里还有哪几页，能换（带 options.sheets[name].sourceSheet 再认）
 * @param headerRow   表头在第几行（Excel 行号）；没认出表头是 0，rows 是空的
 * @param optional    可有可无的表（物料的 SKU、多单位……）
 * @param fields      这个导入要的字段，照模板的顺序
 * @param columns     文件里的各列（表头有字的，和指定了对哪个字段的）
 * @param rows        认出来的行：空行、合计行不在里面
 * @param skipped     跳过的行：合计、小计、总计
 */
public record ImportPreviewSheet(String name, String sourceSheet, List<String> otherSheets, int headerRow, boolean optional,
                                 List<ImportField> fields, List<ImportSourceColumn> columns, List<ImportPreviewRow> rows,
                                 List<Skipped> skipped) {

    /**
     * 跳过的一行。
     *
     * @param row  Excel 行号
     * @param text 这一行第一个有字的格子（合计、小计……）
     */
    public record Skipped(int row, String text) {
    }
}
