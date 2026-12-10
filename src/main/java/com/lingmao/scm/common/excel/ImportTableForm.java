package com.lingmao.scm.common.excel;

import java.util.List;
import java.util.Map;

/**
 * 页面上改好的表（RFC 034，前端类型 ImportTableForm）：POST 到原来的 …/import，Content-Type: application/json。
 * 检查、写入和传文件一样；行号照预览带回来的，问题按它标回格子。
 *
 * @param sheets 每张表：名字（预览里的 ImportPreviewSheet.name，一张表的导入是 null）和行
 * @param fields 原来和文件一起放在表单里的字段（账号导入的初始密码 password）；不进幂等指纹
 */
public record ImportTableForm(List<Sheet> sheets, Map<String, String> fields) {

    public ImportTableForm {
        sheets = sheets == null ? List.of() : sheets;
        fields = fields == null ? Map.of() : fields;
    }

    /**
     * 一张表。
     *
     * @param name 预览里的 ImportPreviewSheet.name；一张表的导入是 null
     * @param rows 行：行号 + 字段名 → 字
     */
    public record Sheet(String name, List<ImportPreviewRow> rows) {

        public Sheet {
            rows = rows == null ? List.of() : rows;
        }
    }
}
