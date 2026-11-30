package com.lingmao.scm.module.settle.dto;

import java.util.List;

/**
 * 识别出来（或人核对改过）的一张表（RFC 022 §4）：rows 第一行一般是表头，格子都是原文；
 * 存 stl_ocr_task.result / confirmed（JSONB）
 *
 * @param rows    一行一个数组，格子是原文（"1,280.00""11-03"），空格子是 ""
 * @param unclear 模型拿不准的地方，如"第 3 行金额：可能是 1280 或 1230"；人改过的表上是 null
 */
public record OcrTable(List<List<String>> rows, List<String> unclear) {
}
