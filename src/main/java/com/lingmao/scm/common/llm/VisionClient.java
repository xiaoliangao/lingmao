package com.lingmao.scm.common.llm;

import com.lingmao.scm.common.http.BoundedHttp;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 看图的模型（RFC 022 §4）：OpenAI 兼容的 {@code POST <地址>/chat/completions}，图片用 data URL 放进 user 消息。
 * 国内的通义千问（百炼按量付费）、智谱、Kimi，自己部署的 vLLM、Ollama 都认这个格式；地址、Key、模型名由调用方给
 * （管理后台 › AI 功能 配的）。
 * <p>
 * 出错抛 {@link VisionException}，message 是给人看的一句话（不含 Key）：只用本地提示，不透传服务方的报错。
 * <p>
 * 百炼的混合思考模型（qwen3.5-plus 起默认先"思考"再回答）：抄表、"试一下"用不着思考，白等几十秒、白花 token，
 * 所以发给百炼的请求带 {@code enable_thinking: false}；只会思考的模型（qwq、*-thinking）不认这一项回 400，就去掉再问一次。
 * 助手那边同样处理（assistant/src/llm.ts）
 */
@Slf4j
@Component
public class VisionClient {
    static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;

    /** 百炼的地址：dashscope.aliyuncs.com、dashscope-intl.aliyuncs.com 这类 */
    private static final Pattern DASHSCOPE = Pattern.compile("^https?://([a-z0-9-]+\\.)*dashscope[a-z0-9-]*\\.aliyuncs\\.com(:\\d+)?(/.*)?$",
            Pattern.CASE_INSENSITIVE);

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
        boolean thinkingOff = turnsOffThinking(s.baseUrl());
        if (thinkingOff) {
            body.put("enable_thinking", false);
        }

        Answer res = send(s, body, timeout);
        if (res.status() == 400 && thinkingOff) {
            // 只会思考的模型不认 enable_thinking=false：去掉再问一次
            body.remove("enable_thinking");
            res = send(s, body, timeout);
        }
        if (res.status() != 200) {
            log.warn("识别服务请求失败，状态码 {}", res.status());
            throw new VisionException(describe(res.status()));
        }
        JsonNode choice = res.node().path("choices").path(0);
        if (res.node().hasNonNull("error")) {
            throw new VisionException("识别服务处理失败，请稍后再试");
        }
        if ("length".equals(choice.path("finish_reason").asString(""))) {
            throw new VisionException("识别结果不完整，请把表格拆成几份再识别");
        }
        String text = choice.path("message").path("content").asString("");
        if (text.isBlank()) {
            throw new VisionException("识别服务没回内容");
        }
        JsonNode usage = res.node().path("usage");
        return new Reply(text, usage.path("prompt_tokens").asInt(0), usage.path("completion_tokens").asInt(0));
    }

    /** 发给百炼的请求关掉思考（见类注释）；测试里改成 true 看重试 */
    boolean turnsOffThinking(String baseUrl) {
        return isDashScope(baseUrl);
    }

    static boolean isDashScope(String baseUrl) {
        return baseUrl != null && DASHSCOPE.matcher(baseUrl).matches();
    }

    private record Answer(int status, JsonNode node) {
    }

    private Answer send(VisionSettings s, Map<String, Object> body, Duration timeout) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(s.baseUrl() + "/chat/completions"))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + s.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
        BoundedHttp.Response res;
        try {
            res = BoundedHttp.send(http, req, MAX_RESPONSE_BYTES);
        } catch (BoundedHttp.TooLarge e) {
            throw new VisionException("识别服务返回的内容过大，请把表格拆成几份再识别");
        } catch (java.net.http.HttpTimeoutException e) {
            throw new VisionException("识别服务 " + timeout.toSeconds() + " 秒没回话，超时了");
        } catch (IOException e) {
            log.warn("识别服务连接失败，异常类型 {}", e.getClass().getSimpleName());
            throw new VisionException("连不上识别服务，请检查地址和网络");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new VisionException("识别被中断");
        }
        // 错误页可能含请求原文，按状态码处理，不解析也不记录正文。
        if (res.statusCode() != 200) return new Answer(res.statusCode(), null);
        try {
            return new Answer(res.statusCode(), json.readTree(res.body()));
        } catch (RuntimeException e) {
            throw new VisionException("识别服务回的不是 JSON（HTTP " + res.statusCode() + "）：地址要写到 /v1 为止");
        }
    }

    private static String describe(int status) {
        String why = switch (status) {
            case 401, 403 -> "Key 不对、过期了，或者没开通这个模型";
            case 404 -> "地址或模型名不对";
            case 429 -> "调用太频繁或额度用完了";
            default -> status >= 500 ? "识别服务暂时不可用" : "识别服务拒绝了请求";
        };
        return why + "（HTTP " + status + "）";
    }

    /** 识别服务出错：message 给人看 */
    public static final class VisionException extends RuntimeException {
        VisionException(String message) {
            super(message);
        }
    }
}
