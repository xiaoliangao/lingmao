package com.lingmao.scm.module.system.dto;

import java.time.OffsetDateTime;

/**
 * 管理后台 › AI 功能：模型服务现在的参数（RFC 022 §7）。Key 不回原文，只回后 4 位。
 *
 * @param assistantReady   地址、Key、助手的模型都有、Key 解得开：助手能用（还要开着 AI 功能）
 * @param visionReady      地址、Key、识别的模型都有、Key 解得开：对账单上能识别照片、PDF（还要开着 AI 功能）
 * @param baseUrl          OpenAI 兼容接口的地址，到 /v1 为止
 * @param assistantModel   助手用的模型名
 * @param visionModel      识别用的模型名
 * @param mode             数据去哪：external 外部的模型服务（数据出公司）/ self-hosted 内网自己部署的（地址是内网 IP、localhost、
 *                         不带点的主机名）；没填地址是 null。打开开关前的弹窗、助手卡片上说给用户听
 * @param keyHint          Key 的后 4 位，如 ****abcd；没填是 null
 * @param secretUnreadable 存的 Key 解不开（换了服务器或 JWT_SECRET），要重填
 * @param updateTime       上次保存的时间
 * @param updateByName     谁保存的
 */
public record AiModelVO(boolean assistantReady, boolean visionReady, String baseUrl, String assistantModel, String visionModel,
                        String mode, String keyHint, boolean secretUnreadable,
                        OffsetDateTime updateTime, String updateByName) {
}
