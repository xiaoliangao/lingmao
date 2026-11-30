package com.lingmao.scm.module.system.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 保存识别服务的参数（RFC 022 §2）。保存不调模型；存好以后点"试一下"才真的调一次。
 *
 * @param baseUrl OpenAI 兼容接口的地址，写到 /v1 为止，如百炼按量付费的 https://dashscope.aliyuncs.com/compatible-mode/v1；
 *                多写了 /chat/completions 会去掉
 * @param apiKey  Key；空着是不改，用上次存的
 * @param model   模型名，要能看图（视觉模型），如 qwen-vl-max、qwen3-vl-plus
 */
public record OcrConfigReq(
        @NotBlank(message = "填接口地址") @Size(max = 255, message = "地址最长 255 个字")
        @Pattern(regexp = "\\s*https?://\\S+\\s*", message = "地址要以 http:// 或 https:// 开头") String baseUrl,
        @Size(max = 256, message = "Key 最长 256 个字") String apiKey,
        @NotBlank(message = "填模型名") @Size(max = 64, message = "模型名最长 64 个字") String model) {
}
