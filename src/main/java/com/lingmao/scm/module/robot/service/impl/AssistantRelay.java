package com.lingmao.scm.module.robot.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkClient;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.system.service.AuthService;
import com.lingmao.scm.module.system.service.DingTalkRobotService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 钉钉里问数（RFC 035 §3.4）：替本人换一张几分钟的助手令牌，调助手服务的 {@code POST /assistant/chat}，
 * 和网页上的助手同一条路（只读、AI 开关、助手权限、每天的次数、联系方式不发给模型）。
 * 助手的 SSE 转成钉钉 AI 卡片流式出字；卡片投不出去、半路出错就等答完用一整段 markdown 回。
 * 回答里的站内链接换成系统外网地址开头的，没配外网地址只留文字。同一个人 30 分钟内接着上一个对话问
 */
@Slf4j
@Component
class AssistantRelay {

    /** 卡片多久推一次字（钉钉流式接口有频率限制） */
    static final Duration PUSH_EVERY = Duration.ofMillis(600);
    /** 一句最多等多久 */
    static final Duration MAX_WAIT = Duration.ofMinutes(5);
    /** 钉钉一条消息放不下太长的：超过就截断 */
    static final int MAX_CHARS = 6000;
    private static final Pattern LINK = Pattern.compile("\\[([^\\]\\n]+)]\\((/[^)\\s]*)\\)");

    private final AuthService authService;
    private final DingTalkClient client;
    private final DingTalkRobotService robotSettings;
    private final RobotSessions sessions;
    private final RobotReply reply;
    private final JsonMapper json;
    private final Clock clock;
    private final String assistantUrl;
    private final String publicUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    AssistantRelay(AuthService authService, DingTalkClient client, DingTalkRobotService robotSettings, RobotSessions sessions,
                   RobotReply reply, JsonMapper json, Clock clock,
                   @Value("${scm.assistant.url:http://127.0.0.1:8091}") String assistantUrl,
                   @Value("${scm.public-url:}") String publicUrl) {
        this.authService = authService;
        this.client = client;
        this.robotSettings = robotSettings;
        this.sessions = sessions;
        this.reply = reply;
        this.json = json;
        this.clock = clock;
        this.assistantUrl = assistantUrl.replaceAll("/+$", "");
        this.publicUrl = publicUrl == null ? "" : publicUrl.replaceAll("/+$", "");
    }

    /** 助手答一句的结果：text 是要给人看的（答案，或者为什么没答） */
    record Answer(boolean ok, String text) {
    }

    void ask(long userId, String staffId, String webhook, String question) {
        AuthService.RobotToken token;
        try {
            token = authService.robotAssistantToken(userId);
        } catch (BizException e) {
            reply.text(webhook, e.getMessage());
            return;
        }
        Card card = open(staffId);
        if (card == null) {
            reply.text(webhook, "收到，在查…");
        }
        try {
            Answer a = chat(userId, token.token(), question, card);
            String text = trim(links(a.text()));
            if (card == null || !card.finish(text)) {
                reply.text(webhook, text);
            }
        } finally {
            try {
                authService.revokeRobotToken(token.jti());
            } catch (RuntimeException e) {
                log.warn("dingtalk_robot_token_revoke_failed {}", e.getClass().getSimpleName());
            }
        }
    }

    /** 问一句；接着的对话找不到了（被删、过期）就开新的再问一次 */
    private Answer chat(long userId, String token, String question, Card card) {
        String conversation = sessions.conversation(userId);
        Exchange e = post(userId, token, question, conversation, card);
        if (e.status() == 404 && conversation != null) {
            sessions.resetConversation(userId);
            e = post(userId, token, question, null, card);
        }
        return e.answer();
    }

    private record Exchange(int status, Answer answer) {
    }

    private Exchange post(long userId, String token, String question, String conversation, Card card) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", question);
        if (conversation != null) {
            body.put("conversationId", conversation);
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(assistantUrl + "/assistant/chat"))
                .timeout(Duration.ofMinutes(2))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
        HttpResponse<Stream<String>> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofLines());
        } catch (ConnectException e) {
            return new Exchange(0, new Answer(false, "智能助手没开（连不上），找管理员看看"));
        } catch (HttpTimeoutException e) {
            return new Exchange(0, new Answer(false, "智能助手太久没回，稍后再问"));
        } catch (IOException e) {
            return new Exchange(0, new Answer(false, "连智能助手出错了，稍后再问"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Exchange(0, new Answer(false, "被打断了，再问一次"));
        }
        String type = res.headers().firstValue("Content-Type").orElse("");
        if (res.statusCode() != 200 || !type.startsWith("text/event-stream")) {
            String raw;
            try (Stream<String> lines = res.body()) {
                raw = lines.collect(Collectors.joining("\n"));
            }
            String msg;
            try {
                msg = json.readTree(raw).path("msg").asString("");
            } catch (RuntimeException ex) {
                msg = "";
            }
            return new Exchange(res.statusCode(), new Answer(false, msg.isEmpty() ? "智能助手没答（HTTP " + res.statusCode() + "）" : msg));
        }
        StringBuilder text = new StringBuilder();
        String[] done = {null, null};
        Instant until = clock.instant().plus(MAX_WAIT);
        try (Stream<String> lines = res.body()) {
            events(lines.iterator(), (event, data) -> {
                switch (event) {
                    case "meta" -> sessions.saveConversation(userId, data.path("conversationId").asString(null));
                    case "delta" -> {
                        text.append(data.path("text").asString(""));
                        if (card != null) {
                            card.progress(links(text.toString()), false);
                        }
                    }
                    case "tool" -> {
                        String label = data.path("label").asString("");
                        if (card != null && "running".equals(data.path("status").asString("")) && !label.isEmpty()) {
                            String head = text.isEmpty() ? "" : links(text.toString()) + "\n\n";
                            card.progress(head + "_正在查：" + label + "…_", true);
                        }
                    }
                    case "done" -> done[0] = data.path("text").asString(null);
                    case "error" -> done[1] = data.path("message").asString("没答出来");
                    default -> {
                    }
                }
                return done[0] == null && done[1] == null && clock.instant().isBefore(until);
            });
        } catch (UncheckedIOException e) {
            done[1] = "连智能助手断了，稍后再问";
        }
        if (done[0] != null) {
            return new Exchange(200, new Answer(true, done[0]));
        }
        String partial = text.toString().strip();
        String why = done[1] != null ? done[1] : "答得太久了，换个问法或者缩小范围再问";
        return new Exchange(200, new Answer(false, partial.isEmpty() ? why : partial + "\n\n（" + why + "）"));
    }

    /**
     * 读 SSE：每个事件交给 onEvent(事件名, data 的 JSON)，它返回 false 就不再读。注释行（: keepalive）跳过
     */
    void events(Iterator<String> lines, BiPredicate<String, JsonNode> onEvent) {
        String event = null;
        StringBuilder data = new StringBuilder();
        while (lines.hasNext()) {
            String line = lines.next();
            if (line.isEmpty()) {
                if (!data.isEmpty()) {
                    JsonNode node;
                    try {
                        node = json.readTree(data.toString());
                    } catch (RuntimeException e) {
                        node = json.createObjectNode();
                    }
                    if (!onEvent.test(event == null ? "message" : event, node)) {
                        return;
                    }
                }
                event = null;
                data.setLength(0);
            } else if (line.startsWith(":")) {
                continue;
            } else if (line.startsWith("event:")) {
                event = line.substring(6).strip();
            } else if (line.startsWith("data:")) {
                if (!data.isEmpty()) {
                    data.append('\n');
                }
                data.append(line.substring(5).stripLeading());
            }
        }
    }

    /** 站内链接 [文字](/页面) → 外网地址开头的；没配外网地址只留文字 */
    String links(String markdown) {
        if (markdown == null) {
            return "";
        }
        Matcher m = LINK.matcher(markdown);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String to = publicUrl.isEmpty() ? m.group(1) : "[" + m.group(1) + "](" + publicUrl + m.group(2) + ")";
            m.appendReplacement(out, Matcher.quoteReplacement(to));
        }
        m.appendTail(out);
        return out.toString();
    }

    static String trim(String text) {
        String t = text == null ? "" : text.strip();
        if (t.isEmpty()) {
            return "没答出来，换个问法再问";
        }
        return t.length() > MAX_CHARS ? t.substring(0, MAX_CHARS) + "…\n\n（太长了，到系统里的智能助手看全文）" : t;
    }

    // ---- AI 卡片 ----

    /** 投一张卡片；没配模板、投不出去是 null（退回 markdown） */
    private Card open(String staffId) {
        String template = robotSettings.cardTemplateId();
        if (template.isEmpty()) {
            return null;
        }
        String outTrackId = "scm-" + UUID.randomUUID();
        Map<String, String> data = new LinkedHashMap<>();
        data.put("flowStatus", DingTalkClient.CARD_PROCESSING);
        data.put(DingTalkClient.CARD_CONTENT_KEY, "");
        data.put("staticMsgContent", "");
        data.put("sys_full_json_obj", "{\"order\":[\"" + DingTalkClient.CARD_CONTENT_KEY + "\"]}");
        try {
            client.createCard(template, outTrackId, staffId, data);
            return new Card(outTrackId);
        } catch (RuntimeException e) {
            log.warn("dingtalk_robot_card_failed {}", e.getMessage());
            return null;
        }
    }

    /** 一张在出字的卡片；钉钉报错了就不再推（alive=false），最后用 markdown 回 */
    final class Card {
        private final String outTrackId;
        private boolean alive = true;
        private boolean inputing;
        private Instant lastPush = Instant.EPOCH;
        private String lastContent = "";

        Card(String outTrackId) {
            this.outTrackId = outTrackId;
        }

        void progress(String content, boolean force) {
            Instant now = clock.instant();
            if (!alive || content.equals(lastContent) || (!force && now.isBefore(lastPush.plus(PUSH_EVERY)))) {
                return;
            }
            try {
                if (!inputing) {
                    client.updateCard(outTrackId, Map.of("flowStatus", DingTalkClient.CARD_INPUTING));
                    inputing = true;
                }
                client.streamCard(outTrackId, trim(content), false);
                lastPush = now;
                lastContent = content;
            } catch (RuntimeException e) {
                alive = false;
                log.warn("dingtalk_robot_card_stream_failed {}", e.getMessage());
            }
        }

        /** 推完最后的全文、标成完成；推不上返回 false */
        boolean finish(String content) {
            if (!alive) {
                return false;
            }
            try {
                client.streamCard(outTrackId, content, true);
                client.updateCard(outTrackId, Map.of("flowStatus", DingTalkClient.CARD_FINISHED, DingTalkClient.CARD_CONTENT_KEY, content));
                return true;
            } catch (RuntimeException e) {
                log.warn("dingtalk_robot_card_finish_failed {}", e.getMessage());
                return false;
            }
        }
    }
}
