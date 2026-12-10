package com.lingmao.scm.common.excel;

import java.util.Map;

/**
 * 认出来的一行（RFC 034，前端类型 ImportPreviewRow）；页面上改好的表发回来也是这个样子。
 *
 * @param row   Excel 里的行号（表头所在行照 Excel 数）；改好的表发回去时原样带上，问题按它标回格子
 * @param cells 字段名 → 格子的字（公式取 Excel 存下的结果，数字按显示的字，竖着合并的每行都有）；空着的不出现
 */
public record ImportPreviewRow(int row, Map<String, String> cells) {

    public ImportPreviewRow {
        cells = cells == null ? Map.of() : cells;
    }
}
