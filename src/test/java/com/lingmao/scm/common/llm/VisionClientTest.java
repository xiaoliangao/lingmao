package com.lingmao.scm.common.llm;

import com.lingmao.scm.common.llm.VisionClient.VisionException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 看图模型（RFC 022 §4）：本机起一个假的 OpenAI 兼容服务，看请求发得对不对、错误怎么翻成人话 */
class VisionClientTest {

    private HttpServer server;
    private final AtomicReference<String> auth = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    /** 装成只会思考的模型：请求里带 enable_thinking 就回 400 */
    private volatile boolean thinkingOnly = false;
    private volatile String reply = "{\"choices\":[{\"message\":{\"content\":\"{\\\"rows\\\":[]}\"}}],\"usage\":{\"prompt_tokens\":812,\"completion_tokens\":34}}";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            auth.set(ex.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            bodies.add(body.get());
            boolean reject = thinkingOnly && body.get().contains("enable_thinking");
            byte[] b = (reject ? "{\"error\":{\"message\":\"The value of the enable_thinking parameter is restricted to True.\"}}" : reply)
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(reject ? 400 : status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private VisionSettings settings() {
        return new VisionSettings("http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "sk-test", "qwen-vl-max");
    }

    /** 规则：Key 放 Bearer；图片是 data URL，跟在文字前面；temperature 0；回的文字和用量取出来；toString 不带 Key */
    @Test
    void ask_sendsImageAndReadsUsage() {
        VisionClient c = new VisionClient(JsonMapper.builder().build());
        VisionClient.Reply r = c.ask(settings(), "角色", "抄表", List.of(new VisionClient.Image("image/png", new byte[]{1, 2, 3})),
                Duration.ofSeconds(5));
        assertThat(auth.get()).isEqualTo("Bearer sk-test");
        assertThat(body.get()).contains("\"model\":\"qwen-vl-max\"", "\"temperature\":0", "data:image/png;base64,AQID", "\"text\":\"抄表\"");
        assertThat(body.get().indexOf("image_url")).isLessThan(body.get().indexOf("\"text\":\"抄表\""));
        assertThat(r.text()).isEqualTo("{\"rows\":[]}");
        assertThat(r.inputTokens()).isEqualTo(812);
        assertThat(r.outputTokens()).isEqualTo(34);
        assertThat(settings().toString()).doesNotContain("sk-test");
    }

    /** 规则：Key 不对、模型名不对、回的不是 JSON、连不上：只给本地提示，日志里不记服务方的原话 */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void errors_inPlainWords(CapturedOutput output) {
        VisionClient c = new VisionClient(JsonMapper.builder().build());
        List<VisionClient.Image> img = List.of(new VisionClient.Image("image/png", new byte[]{1}));

        status = 401;
        reply = "{\"error\":{\"message\":\"UPSTREAM-MARK-6dc624\",\"code\":\"invalid_api_key\"}}";
        assertThatThrownBy(() -> c.ask(settings(), "s", "p", img, Duration.ofSeconds(5)))
                .isInstanceOf(VisionException.class).hasMessageContaining("Key 不对").hasMessageNotContaining("UPSTREAM-MARK-6dc624");
        assertThat(output.getAll()).doesNotContain("UPSTREAM-MARK-6dc624");

        status = 404;
        reply = "{\"error\":{\"message\":\"model not found\"}}";
        assertThatThrownBy(() -> c.ask(settings(), "s", "p", img, Duration.ofSeconds(5)))
                .isInstanceOf(VisionException.class).hasMessageContaining("模型名不对");

        status = 200;
        reply = "<html>login</html>";
        assertThatThrownBy(() -> c.ask(settings(), "s", "p", img, Duration.ofSeconds(5)))
                .isInstanceOf(VisionException.class).hasMessageContaining("/v1");

        VisionSettings nowhere = new VisionSettings("http://127.0.0.1:1/v1", "k", "m");
        assertThatThrownBy(() -> c.ask(nowhere, "s", "p", img, Duration.ofSeconds(5)))
                .isInstanceOf(VisionException.class).hasMessageContaining("连不上");
    }

    @Test
    void responseLimitsAreDifferentForSuccessAndError() {
        VisionClient client = new VisionClient(JsonMapper.builder().build());
        reply = "x".repeat(VisionClient.MAX_RESPONSE_BYTES + 1);
        assertThatThrownBy(() -> client.ask(settings(), "角色", "问题", List.of(), Duration.ofSeconds(5)))
                .isInstanceOf(VisionException.class).hasMessageContaining("过大");
        status = 503;
        reply = "x".repeat(64 * 1024 + 1);
        assertThatThrownBy(() -> client.ask(settings(), "角色", "问题", List.of(), Duration.ofSeconds(5)))
                .isInstanceOf(VisionException.class).hasMessageContaining("过大");
    }

    /** 规则：百炼的地址才关思考（别家不认这个参数）；只会思考的模型回 400 就去掉 enable_thinking 再问一次 */
    @Test
    void dashScope_turnsOffThinking_retriesWithoutForThinkingOnlyModels() {
        assertThat(VisionClient.isDashScope("https://dashscope.aliyuncs.com/compatible-mode/v1")).isTrue();
        assertThat(VisionClient.isDashScope("https://dashscope-intl.aliyuncs.com/compatible-mode/v1")).isTrue();
        assertThat(VisionClient.isDashScope("https://api.openai.com/v1")).isFalse();
        assertThat(VisionClient.isDashScope("https://dashscope.aliyuncs.com.evil.example/v1")).isFalse();
        assertThat(VisionClient.isDashScope("http://127.0.0.1:8000/v1")).isFalse();

        VisionClient plain = new VisionClient(JsonMapper.builder().build());
        plain.ask(settings(), "角色", "只回两个字", List.of(), Duration.ofSeconds(5));
        assertThat(body.get()).doesNotContain("enable_thinking");

        VisionClient dashScope = new VisionClient(JsonMapper.builder().build()) {
            @Override
            boolean turnsOffThinking(String baseUrl) {
                return true;
            }
        };
        bodies.clear();
        dashScope.ask(settings(), "角色", "只回两个字", List.of(), Duration.ofSeconds(5));
        assertThat(bodies).hasSize(1);
        assertThat(bodies.getFirst()).contains("\"enable_thinking\":false");

        thinkingOnly = true;
        bodies.clear();
        VisionClient.Reply r = dashScope.ask(settings(), "角色", "只回两个字", List.of(), Duration.ofSeconds(5));
        assertThat(r.inputTokens()).isEqualTo(812);
        assertThat(bodies).hasSize(2);
        assertThat(bodies.get(1)).doesNotContain("enable_thinking");
    }
}
