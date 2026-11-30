package com.lingmao.scm.common.llm;

/**
 * 看图模型的参数（管理后台 › 识别服务，RFC 022 §2）
 *
 * @param baseUrl OpenAI 兼容接口的地址，到 /v1 为止（后面拼 /chat/completions），末尾不带 /
 * @param apiKey  Key
 * @param model   模型名，要能看图（如通义千问的 qwen-vl-max、qwen3-vl-plus）
 */
public record VisionSettings(String baseUrl, String apiKey, String model) {

    @Override
    public String toString() {
        return "VisionSettings[baseUrl=" + baseUrl + ", model=" + model + "]";   // 不把 Key 打进日志
    }
}
