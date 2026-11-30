package com.lingmao.scm.common.llm;

/**
 * 模型服务的参数（管理后台 › AI 功能，RFC 022 §7）：对账单识别用看图的模型，助手的"试一下"用助手的模型
 *
 * @param baseUrl OpenAI 兼容接口的地址，到 /v1 为止（后面拼 /chat/completions），末尾不带 /
 * @param apiKey  Key
 * @param model   模型名：识别用的要能看图（如通义千问的 qwen-vl-max、qwen3-vl-plus）
 */
public record VisionSettings(String baseUrl, String apiKey, String model) {

    @Override
    public String toString() {
        return "VisionSettings[baseUrl=" + baseUrl + ", model=" + model + "]";   // 不把 Key 打进日志
    }
}
