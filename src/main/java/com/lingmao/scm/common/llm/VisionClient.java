package com.lingmao.scm.common.llm;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 看图的模型（RFC 022 §4）：OpenAI 兼容的 {@code POST <地址>/chat/completions}，图片用 data URL 放进 user 消息。
 * 国内的通义千问（百炼按量付费）、智谱、Kimi，自己部署的 vLLM、Ollama 都认这个格式；地址、Key、模型名由调用方给
 * （管理后台 › AI 功能 配的）。
 * <p>
 * 出错抛 {@link VisionException}，message 是给人看的一句话（不含 Key）：连不上、超时、Key 不对、模型名不对、服务方的原话
 */
@Component
public class VisionClient {

    private final JsonMapper json;
    private final HttpClient http;

    public VisionClient(JsonMapper json) {
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    /** 一张图：mime 如 image/jpeg */
    public record Image(String mime, byte[] bytes) {
    }

    /** 模型回的文字和用量（服务没给用量是 0） */
    public record Reply(String text, int inputTokens, int outputTokens) {
    }

    /**
     * 问一次：system 是角色说明，prompt 是这次要做的事，images 跟在 prompt 前面。temperature 0（抄表不要发挥）。
     * 没有图时 content 直接是字符串：只认文字的模型（助手的"试一下"）有的不收分段的写法
     */
    public Reply ask(VisionSettings s, String system, String prompt, List<Image> images, Duration timeout) {
        List<Object> parts = new ArrayList<>();
        for (Image img : images) {
            String url = "data:" + img.mime() + ";base64," + Base64.getEncoder().encodeToString(img.bytes());
            parts.add(Map.of("type", "image_url", "image_url", Map.of("url", url)));
        }
        parts.add(Map.of("type", "text", "text", prompt));
        Object content = images.isEmpty() ? prompt : parts;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", s.model());
        body.put("temperature", 0);
        body.put("messages", List.of(Map.of("role", "system", "content", system), Map.of("role", "user", "content", content)));

        HttpRequest req = HttpRequest.newBuilder(URI.create(s.baseUrl() + "/chat/completions"))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + s.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
        HttpResponse<String> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (java.net.http.HttpTimeoutException e) {
            throw new VisionException("识别服务 " + timeout.toSeconds() + " 秒没回话，超时了");
        } catch (IOException e) {
            throw new VisionException("连不上识别服务（" + e.getClass().getSimpleName() + "）：看看地址对不对、服务器能不能上外网");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VisionException("识别被中断");
        }
        JsonNode node;
        try {
            node = json.readTree(res.body());
        } catch (RuntimeException e) {
            throw new VisionException("识别服务回的不是 JSON（HTTP " + res.statusCode() + "）：地址要写到 /v1 为止");
        }
        if (res.statusCode() != 200) {
            throw new VisionException(describe(res.statusCode(), node));
        }
        String text = node.path("choices").path(0).path("message").path("content").asString("");
        if (text.isBlank()) {
            throw new VisionException("识别服务没回内容");
        }
        JsonNode usage = node.path("usage");
        return new Reply(text, usage.path("prompt_tokens").asInt(0), usage.path("completion_tokens").asInt(0));
    }

    /** 服务方报错：常见的几种翻成人话，其余带上原话 */
    static String describe(int status, JsonNode node) {
        JsonNode err = node.path("error");
        String said = err.isObject() ? err.path("message").asString("") : node.path("message").asString(err.asString(""));
        if (said.length() > 200) {
            said = said.substring(0, 200) + "…";
        }
        String why = switch (status) {
            case 401, 403 -> "Key 不对、过期了，或者没开通这个模型";
            case 404 -> "地址或模型名不对";
            case 429 -> "调用太频繁或额度用完了";
            default -> status >= 500 ? "识别服务暂时不可用" : "识别服务拒绝了请求";
        };
        return why + "（HTTP " + status + (said.isBlank() ? "" : "：" + said) + "）";
    }

    /** 识别服务出错：message 给人看 */
    public static final class VisionException extends RuntimeException {
        public VisionException(String message) {
            super(message);
        }
    }
}
