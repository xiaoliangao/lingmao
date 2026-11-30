package com.lingmao.scm.module.settle.dto;

import java.time.OffsetDateTime;

/**
 * 管理后台 › AI 功能 的"最近的识别"一行（RFC 022 §4.6、§7）：谁、哪张对账单、几页、用量、成没成
 *
 * @param id           识别 id
 * @param statementId  对账单 id
 * @param statementNo  对账单号
 * @param partnerName  供应商或加工厂
 * @param pages        页数
 * @param model        模型
 * @param status       DONE 识别完 / FAILED 失败 / COMPARED 核对完拿去比对了
 * @param error        失败原因
 * @param editedCells  人改了几个格子（比对了才有）
 * @param inputTokens  用量：输入
 * @param outputTokens 用量：输出
 * @param durationMs   用时（毫秒）
 * @param createByName 谁识别的
 * @param createTime   什么时候
 */
public record OcrTaskRow(long id, long statementId, String statementNo, String partnerName, int pages, String model, String status,
                         String error, Integer editedCells, Integer inputTokens, Integer outputTokens, Integer durationMs,
                         String createByName, OffsetDateTime createTime) {
}
