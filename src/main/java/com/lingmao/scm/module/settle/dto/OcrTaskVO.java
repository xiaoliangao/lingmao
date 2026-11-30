package com.lingmao.scm.module.settle.dto;

import java.util.List;

/**
 * 识别结果（RFC 022 §4）：给人核对的表 + 原件（页面左右对照）
 *
 * @param id           识别的 id，比对时带上
 * @param files        原件（地址带签名）
 * @param pages        交给识别服务的页数
 * @param model        用的模型
 * @param rows         认出的表，第一行一般是表头
 * @param unclear      模型拿不准的地方
 * @param inputTokens  用量：输入
 * @param outputTokens 用量：输出
 * @param durationMs   用时（毫秒）
 */
public record OcrTaskVO(long id, List<OcrFile> files, int pages, String model, List<List<String>> rows, List<String> unclear,
                        int inputTokens, int outputTokens, int durationMs) {
}
