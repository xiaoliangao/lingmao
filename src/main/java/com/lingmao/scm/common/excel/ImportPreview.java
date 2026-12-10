package com.lingmao.scm.common.excel;

import java.util.List;

/**
 * POST …/import-preview 的返回（RFC 034，前端类型 ImportPreview）：只认、只查，不写库。
 *
 * @param sheets 认出来的表：一张表的导入一张，几张表的导入照这个导入的表的顺序（文件里没有的可有可无的表也在，sourceSheet 是 null）
 * @param notes  认出来的那几句，后端拼好，照顺序显示
 * @param errors 照这个导入的全部规则查出来的问题（格式、文件里重复、库里重复、引用的东西在不在），和 1003 的清单一样；空的就是能导
 */
public record ImportPreview(List<ImportPreviewSheet> sheets, List<Note> notes, List<ImportError> errors) {

    /**
     * 一句说明。
     *
     * @param level ok 打勾、info 灰点、warn 琥珀
     * @param text  说的话
     */
    public record Note(String level, String text) {

        public static Note ok(String text) {
            return new Note("ok", text);
        }

        public static Note info(String text) {
            return new Note("info", text);
        }

        public static Note warn(String text) {
            return new Note("warn", text);
        }
    }
}
