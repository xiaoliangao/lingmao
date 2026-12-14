package com.lingmao.scm.module.robot.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkClient;
import com.lingmao.scm.module.system.service.AuthService;
import com.lingmao.scm.module.system.service.DingTalkRobotService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** 问数转助手（RFC 035 §3.4）：读助手的 SSE，站内链接换成外网地址 */
class AssistantRelayTest {

    private AssistantRelay relay(String publicUrl) {
        return new AssistantRelay(mock(AuthService.class), mock(DingTalkClient.class), mock(DingTalkRobotService.class),
                new RobotSessions(Clock.systemDefaultZone()), mock(RobotReply.class), JsonMapper.builder().build(),
                Clock.systemDefaultZone(), "http://assistant:8091/", publicUrl);
    }

    @Test
    void streamingAndErrorResponsesShareDeadline() throws Exception {
        for (int status : List.of(503, 200)) {
            var answer = respond(status, "text/event-stream", ": 等待\n", true);
            assertThat(answer.ok()).isFalse();
            assertThat(answer.text()).contains("太久");
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
        }
    }

    @Test
    void rejectsLongLinesLongStreamsAndLargeErrorsWhileReading() throws Exception {
        String type = "text/event-stream";
        var longLine = respond(200, type, "x".repeat(AssistantRelay.MAX_LINE_BYTES + 1), false);
        assertThat(longLine.text()).contains("过大");
        String heartbeats = (":" + "x".repeat(1022) + "\n").repeat(AssistantRelay.MAX_SSE_BYTES / 1024 + 1);
        assertThat(respond(200, type, heartbeats, false).text()).contains("过大");
        assertThat(respond(200, type, ("data:" + "字".repeat(32000) + "\n").repeat(9), false).text()).contains("过大");
        assertThat(respond(200, "application/json", "x".repeat(65537), false).text()).contains("过大");
        assertThat(respond(400, type, "x".repeat(65537), false).text()).contains("过大");
        assertThat(respond(200, type, "event: done\ndata: {\"text\":\"完成\"}\n\n", false))
                .isEqualTo(new AssistantRelay.Answer(true, "完成"));
    }

    private AssistantRelay.Answer respond(int status, String type, String response, boolean hang) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var release = new CountDownLatch(1);
        var sent = new CountDownLatch(1);
        server.createContext("/assistant/chat", ex -> {
            try (ex) {
                ex.getRequestBody().readAllBytes();
                ex.getResponseHeaders().set("Content-Type", type);
                ex.sendResponseHeaders(status, 0);
                ex.getResponseBody().write(response.getBytes(StandardCharsets.UTF_8));
                ex.getResponseBody().flush();
                sent.countDown();
                if (hang) release.await(4, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            var relay = new AssistantRelay(mock(AuthService.class), mock(DingTalkClient.class), mock(DingTalkRobotService.class),
                    new RobotSessions(Clock.systemUTC()), mock(RobotReply.class), JsonMapper.builder().build(),
                    Clock.systemUTC(), "http://127.0.0.1:" + server.getAddress().getPort(), "");
            long start = System.nanoTime();
            var answer = relay.chat(7L, "test", "问题", null, hang ? Duration.ofMillis(600) : Duration.ofSeconds(5));
            if (hang) {
                assertThat(sent.getCount()).isZero();
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
            }
            return answer;
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    /** 规则：按空行分事件，注释行（心跳）跳过，回调返回 false 就不再读 */
    @Test
    void readsSseEvents() {
        List<String> seen = new ArrayList<>();
        relay("").events(List.of(
                "event: meta", "data: {\"conversationId\":\"c1\"}", "",
                ": keepalive", "",
                "event: delta", "data: {\"text\":\"你好\"}", "",
                "event: done", "data: {\"text\":\"你好。\"}", "",
                "event: delta", "data: {\"text\":\"不该读到\"}", "").iterator(), (event, data) -> {
            seen.add(event + ":" + data.toString());
            return !"done".equals(event);
        });
        assertThat(seen).containsExactly("meta:{\"conversationId\":\"c1\"}", "delta:{\"text\":\"你好\"}", "done:{\"text\":\"你好。\"}");
    }

    /** 规则：[文字](/页面) 换成外网地址开头的；没配外网地址只留文字；外部链接不动 */
    @Test
    void rewritesSiteLinks() {
        String md = "看 [PO001](/purchases/12) 和 [外链](https://x.com/a)";
        assertThat(relay("https://scm.example.com/").links(md))
                .isEqualTo("看 [PO001](https://scm.example.com/purchases/12) 和 [外链](https://x.com/a)");
        assertThat(relay("").links(md)).isEqualTo("看 PO001 和 [外链](https://x.com/a)");
        assertThat(AssistantRelay.trim("")).isEqualTo("没答出来，换个问法再问");
        // 地址以 // 开头的不当站内链接（拼到外网地址后面也不对）
        assertThat(relay("https://scm.example.com").links("[x](//evil.example/a)")).isEqualTo("[x](//evil.example/a)");
    }

    /** 规则：助手没处理过的字（出字中途、半截）拼不出链接、图片、HTML，网址去掉（审查 T-b11afc #3） */
    @Test
    void plainNeutralizesRawText() {
        assertThat(AssistantRelay.plain("看 ![x](https://evil.example/s?d=1) 和 [点我](/orders/1) <img src=x> www.evil.example 完"))
                .isEqualTo("看 !［x］(（外部链接已去掉） 和 ［点我］(/orders/1) ＜img src=x> （外部链接已去掉） 完");
    }
}
