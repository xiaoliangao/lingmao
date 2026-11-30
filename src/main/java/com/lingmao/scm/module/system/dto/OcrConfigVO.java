package com.lingmao.scm.module.system.dto;

import java.time.OffsetDateTime;

/**
 * 管理后台 › 识别服务：看图模型现在的参数（RFC 022 §2）。Key 不回原文，只回后 4 位。
 *
 * @param configured       地址、Key、模型名都有、Key 解得开：对账单上能传照片、PDF 识别
 * @param baseUrl          OpenAI 兼容接口的地址，到 /v1 为止
 * @param model            模型名
 * @param keyHint          Key 的后 4 位，如 ****abcd；没填是 null
 * @param secretUnreadable 存的 Key 解不开（换了服务器或 JWT_SECRET），要重填
 * @param updateTime       上次保存的时间
 * @param updateByName     谁保存的
 */
public record OcrConfigVO(boolean configured, String baseUrl, String model, String keyHint, boolean secretUnreadable,
                          OffsetDateTime updateTime, String updateByName) {
}
