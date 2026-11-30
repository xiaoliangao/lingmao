package com.lingmao.scm.module.system.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 保存 AI 功能用的模型服务（RFC 022 §7）：助手和对账单识别共用一个地址、一个 Key，模型名分开填，至少填一个。
 * 保存不调模型；存好以后点"试一下"才真的调。
 *
 * @param baseUrl        OpenAI 兼容接口的地址，写到 /v1 为止，如百炼按量付费的 https://dashscope.aliyuncs.com/compatible-mode/v1；
 *                       多写了 /chat/completions 会去掉
 * @param apiKey         Key；空着是不改，用上次存的
 * @param assistantModel 助手用的模型（问答、替人查系统，要支持工具调用），如 qwen-plus；空着助手用不了
 * @param visionModel    对账单识别用的模型（要能看图），如 qwen-vl-max、qwen3-vl-plus；空着对账单上不能识别照片、PDF
 */
public record AiModelReq(
        @NotBlank(message = "填接口地址") @Size(max = 255, message = "地址最长 255 个字")
        @Pattern(regexp = "\\s*https?://\\S+\\s*", message = "地址要以 http:// 或 https:// 开头") String baseUrl,
        @Size(max = 256, message = "Key 最长 256 个字") String apiKey,
        @Size(max = 64, message = "模型名最长 64 个字") String assistantModel,
        @Size(max = 64, message = "模型名最长 64 个字") String visionModel) {
}
