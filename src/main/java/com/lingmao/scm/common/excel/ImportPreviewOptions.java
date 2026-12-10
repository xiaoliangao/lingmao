package com.lingmao.scm.common.excel;

import com.lingmao.scm.common.exception.BizException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

/**
 * 预览的选项（RFC 034，前端类型 ImportPreviewOptions）：multipart 里的 options 字段（JSON 字符串），不给 = 全自动认。
 *
 * @param sheets 键是 ImportPreviewSheet.name（一张表的导入用 ""）
 */
public record ImportPreviewOptions(Map<String, SheetOption> sheets) {

    /** 接口文档里 options 参数的说明（10 处预览共用） */
    public static final String PARAM = "预览的选项，ImportPreviewOptions 的 JSON：{\"sheets\": {\"表名（一张表的导入用空串）\": "
            + "{\"sourceSheet\": \"认文件里的哪一页\", \"mapping\": {\"字段名\": 第几列（从 0 起），null = 不导这个字段}}}}；不给 = 全自动认";

    /** 什么都不指定：全自动认 */
    public static final ImportPreviewOptions AUTO = new ImportPreviewOptions(Map.of());

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    public ImportPreviewOptions {
        sheets = sheets == null ? Map.of() : sheets;
    }

    /**
     * 一张表怎么认。
     *
     * @param sourceSheet 认文件里的哪一页（页名）；不给 = 自动挑
     * @param mapping     字段名 → 文件里第几列（从 0 起），null = 不导这个字段；没写的字段自动对
     */
    public record SheetOption(String sourceSheet, Map<String, Integer> mapping) {

        public SheetOption {
            mapping = mapping == null ? Map.of() : mapping;
        }
    }

    /** 读 multipart 里的 options 字段；空着 = 全自动。JSON 不对回 400 */
    public static ImportPreviewOptions parse(String json) {
        if (json == null || json.isBlank()) {
            return AUTO;
        }
        try {
            ImportPreviewOptions options = JSON.readValue(json, ImportPreviewOptions.class);
            return options == null ? AUTO : options;
        } catch (JacksonException e) {
            throw new BizException(400, "options 不是这个样子的 JSON：{\"sheets\": {\"表名\": {\"sourceSheet\": \"页名\", \"mapping\": {\"字段\": 列号}}}}");
        }
    }

    SheetOption sheet(String name) {
        return sheets.get(name == null ? "" : name);
    }
}
