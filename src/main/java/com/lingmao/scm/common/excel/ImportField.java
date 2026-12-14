package com.lingmao.scm.common.excel;

import java.util.List;

/**
 * 预览里这个导入要的一个字段（RFC 034，前端类型 ImportField），照模板的顺序。
 *
 * @param name     字段名 = 模板的表头（不带 *），也是行里 cells 的键
 * @param required 必填
 * @param kind     text 文字、integer 整数、decimal 数字、date 日期（YYYY-MM-DD）、choice 从 options 里挑（填显示的字）
 * @param options  choice 的选项（显示的字，只有启用的）；别的类型是空的
 * @param hidden   不在预览表里显示、原样带回去的核对列（盘点表的「盘点校验码」）
 */
public record ImportField(String name, boolean required, String kind, List<String> options, boolean hidden) {

    static ImportField of(ExcelColumn<?, ?> column) {
        return new ImportField(column.header(), column.isRequired(), column.kindName(),
                column.kind() == ExcelColumn.Kind.CHOICE ? column.enabledLabels() : List.of(), column.isHidden());
    }
}
