package com.lingmao.scm.common.excel;

/**
 * 文件里的一列（RFC 034，前端类型 ImportSourceColumn）。
 *
 * @param index  第几列，从 0 起
 * @param header 表头的字；两行表头是"上一行 / 这一行"
 * @param field  对上的字段名；没用上是 null
 */
public record ImportSourceColumn(int index, String header, String field) {
}
