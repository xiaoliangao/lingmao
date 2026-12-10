package com.lingmao.scm.common.dingtalk;

import com.lingmao.scm.common.dingtalk.DingTalkClient.DingTalkException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * 机器人收消息（RFC 035 §3.1）：钉钉 Stream 模式。应用主动连钉钉（{@code /v1.0/gateway/connections/open} 换地址，再连 WebSocket），
 * 不用对外开回调地址。只订机器人收消息一个主题。
 * <p>
 * 管理员开了机器人（{@link DingTalkRobotSwitch}）、钉钉参数配好了、有业务模块收消息（{@link DingTalkInbound}）才连；
 * 断了 5 秒起退避重连（最长 1 分钟）；开关、参数改了，半分钟内断开重连或者停下。3 分钟没收到钉钉任何东西（钉钉会定时发 ping）当断了。
 * 每一帧先回 ACK 再处理；同一条消息（msgId）钉钉重发的只处理一次。消息在虚拟线程里处理，同时最多 16 条，多的回不了就丢（只记日志）。
 * 一个应用实例一条连接；部署包只有一个 app 容器，几个实例时钉钉每条消息只推给其中一条连接
 */
@Component
public class DingTalkStream implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(DingTalkStream.class);
    public static final String BOT_TOPIC = "/v1.0/im/bot/messages/get";
    private static final Duration CHECK = Duration.ofSeconds(30);
    private static final Duration IDLE = Duration.ofMinutes(3);
    private static final Duration MIN_BACKOFF = Duration.ofSeconds(5);
    private static final Duration MAX_BACKOFF = Duration.ofMinutes(1);
    private static final int MAX_BUSY = 16;
    private static final int SEEN = 2000;

    private final DingTalkClient client;
    private final DingTalkSettingsSource settings;
    private final ObjectProvider<DingTalkRobotSwitch> robotSwitch;
    private final ObjectProvider<DingTalkInbound> inbound;
    private final JsonMapper json;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore busy = new Semaphore(MAX_BUSY);
    private final Map<String, Boolean> seen = new LinkedHashMap<>(256, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > SEEN;
        }
    };
    private final Object wake = new Object();

    private volatile boolean running;
    private volatile Thread loop;
    private volatile Connection current;
    private volatile Status status;

    /**
     * 连接现在怎么样（管理后台显示）。state：OFF 没开（或没配好）/ CONNECTING 在连 / CONNECTED 连上了 / ERROR 没连上（error 是原因，过一会儿重试）。
     * since 是进入这个状态的时间，lastMessageAt 是最近收到一条机器人消息的时间
     */
    public record Status(String state, String error, OffsetDateTime since, OffsetDateTime lastMessageAt) {
    }

    public DingTalkStream(DingTalkClient client, DingTalkSettingsSource settings, ObjectProvider<DingTalkRobotSwitch> robotSwitch,
                          ObjectProvider<DingTalkInbound> inbound, JsonMapper json, Clock clock) {
        this.client = client;
        this.settings = settings;
        this.robotSwitch = robotSwitch;
        this.inbound = inbound;
        this.json = json;
        this.clock = clock;
        this.status = new Status("OFF", null, OffsetDateTime.now(clock), null);
    }

    public Status status() {
        return status;
    }

    /** 开关、参数刚改过：不等半分钟，马上看一遍 */
    public void nudge() {
        synchronized (wake) {
            wake.notifyAll();
        }
    }

    @Override
    public void start() {
        running = true;
        loop = Thread.ofVirtual().name("dingtalk-stream").start(this::run);
    }

    @Override
    public void stop() {
        running = false;
        Connection c = current;
        if (c != null) {
            c.close();
        }
        nudge();
        Thread t = loop;
        if (t != null) {
            t.interrupt();
        }
        workers.shutdown();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** 比发件箱晚起、早停（发件箱 SmartLifecycle 用默认相位） */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 100;
    }

    private boolean wanted() {
        DingTalkRobotSwitch sw = robotSwitch.getIfAvailable();
        return inbound.getIfAvailable() != null && sw != null && sw.robotEnabled() && settings.current().usable();
    }

    private String owner() {
        DingTalkSettings s = settings.current();
        return s.clientId() + ":" + Integer.toHexString(s.clientSecret().hashCode());
    }

    private void run() {
        Duration backoff = MIN_BACKOFF;
        while (running) {
            boolean wanted;
            try {
                wanted = wanted();
            } catch (RuntimeException e) {
                // 读设置出错（库暂时连不上）：过一会儿再看
                wanted = false;
            }
            if (!wanted) {
                setStatus("OFF", null);
                pause(CHECK);
                continue;
            }
            String owner = owner();
            try {
                setStatus("CONNECTING", null);
                URI uri = client.openStream(BOT_TOPIC);
                Connection c = new Connection();
                WebSocket ws = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
                        .buildAsync(uri, c).get(15, TimeUnit.SECONDS);
                c.socket = ws;
                current = c;
                setStatus("CONNECTED", null);
                log.info("dingtalk_stream_connected");
                backoff = MIN_BACKOFF;
                String why = hold(c, owner);
                current = null;
                if (why != null) {
                    log.info("dingtalk_stream_closed {}", why);
                }
                if (!running) {
                    break;
                }
                continue;
            } catch (DingTalkException e) {
                setStatus("ERROR", e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                setStatus("ERROR", "连不上钉钉：" + (e instanceof TimeoutException ? "超时" : e.getClass().getSimpleName()));
            }
            log.warn("dingtalk_stream_failed {}", status.error());
            pause(backoff);
            backoff = backoff.multipliedBy(2).compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : backoff.multipliedBy(2);
        }
        setStatus("OFF", null);
    }

    /** 连着，直到断开、开关参数变了、太久没动静；返回为什么断（正常停机是 null） */
    private String hold(Connection c, String owner) {
        while (running) {
            try {
                c.closed.get(CHECK.toMillis(), TimeUnit.MILLISECONDS);
                return "钉钉断开了连接";
            } catch (TimeoutException e) {
                // 照常检查一遍
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                c.close();
                return null;
            } catch (Exception e) {
                return "连接出错：" + e.getClass().getSimpleName();
            }
            boolean keep;
            try {
                keep = wanted() && owner.equals(owner());
            } catch (RuntimeException e) {
                keep = true;   // 读设置出错不算改了
            }
            if (!keep) {
                c.close();
                return "开关或参数改了";
            }
            if (Duration.between(c.lastFrame, clock.instant()).compareTo(IDLE) > 0) {
                c.abort();
                setStatus("ERROR", "很久没收到钉钉的消息，重连");
                return "太久没动静";
            }
        }
        c.close();
        return null;
    }

    private void pause(Duration d) {
        synchronized (wake) {
            try {
                wake.wait(d.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                running = false;
            }
        }
    }

    private void setStatus(String state, String error) {
        Status s = status;
        if (!state.equals(s.state()) || !java.util.Objects.equals(error, s.error())) {
            status = new Status(state, error, OffsetDateTime.now(clock), s.lastMessageAt());
        }
    }

    /**
     * 一帧钉钉发来的消息：先回 ACK（ping 原样回），机器人消息交给 handler（去重以后）。返回要发回去的那一帧；
     * disconnect 返回 null 并让连接断开重连。单独拿出来，不用真连钉钉也能测
     */
    String onFrame(String text, Consumer<JsonNode> handler, Runnable reconnect) {
        JsonNode frame;
        try {
            frame = json.readTree(text);
        } catch (RuntimeException e) {
            log.warn("dingtalk_stream_bad_frame");
            return null;
        }
        String type = frame.path("type").asString("");
        JsonNode headers = frame.path("headers");
        String topic = headers.path("topic").asString("");
        if ("SYSTEM".equals(type)) {
            if ("ping".equals(topic)) {
                ObjectNode ack = json.createObjectNode();
                ack.put("code", 200);
                ack.set("headers", headers);
                ack.put("message", "OK");
                ack.put("data", frame.path("data").asString(""));
                return json.writeValueAsString(ack);
            }
            if ("disconnect".equals(topic)) {
                reconnect.run();
            }
            return null;
        }
        ObjectNode ack = json.createObjectNode();
        ack.put("code", 200);
        ObjectNode h = ack.putObject("headers");
        h.put("contentType", "application/json");
        h.put("messageId", headers.path("messageId").asString(""));
        ack.put("message", "OK");
        ack.put("data", "CALLBACK".equals(type) ? "{\"response\":null}" : "{\"status\":\"SUCCESS\",\"message\":\"success\"}");
        if ("CALLBACK".equals(type) && BOT_TOPIC.equals(topic)) {
            try {
                JsonNode message = json.readTree(frame.path("data").asString(""));
                String id = message.path("msgId").asString(headers.path("messageId").asString(""));
                boolean fresh;
                synchronized (seen) {
                    fresh = id.isEmpty() || seen.put(id, Boolean.TRUE) == null;
                }
                if (fresh) {
                    Status s = status;
                    status = new Status(s.state(), s.error(), s.since(), OffsetDateTime.now(clock));
                    handler.accept(message);
                }
            } catch (RuntimeException e) {
                log.warn("dingtalk_stream_bad_message {}", e.getClass().getSimpleName());
            }
        }
        return json.writeValueAsString(ack);
    }

    /** 交给业务模块，在虚拟线程里跑 */
    private void dispatch(JsonNode message) {
        DingTalkInbound target = inbound.getIfAvailable();
        if (target == null) {
            return;
        }
        if (!busy.tryAcquire()) {
            log.warn("dingtalk_stream_busy dropped");
            return;
        }
        try {
            workers.execute(() -> {
                try {
                    target.onBotMessage(message);
                } catch (RuntimeException e) {
                    log.warn("dingtalk_robot_failed", e);
                } finally {
                    busy.release();
                }
            });
        } catch (RuntimeException e) {
            busy.release();
        }
    }

    /** 一条 WebSocket 连接 */
    private final class Connection implements WebSocket.Listener {
        private final CompletableFuture<Void> closed = new CompletableFuture<>();
        private final StringBuilder partial = new StringBuilder();
        private volatile WebSocket socket;
        private volatile Instant lastFrame = clock.instant();

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            lastFrame = clock.instant();
            partial.append(data);
            if (last) {
                String text = partial.toString();
                partial.setLength(0);
                String reply = onFrame(text, DingTalkStream.this::dispatch, this::close);
                if (reply != null) {
                    send(webSocket, reply);
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
            lastFrame = clock.instant();
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
            lastFrame = clock.instant();
            webSocket.sendPong(message);
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(null);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed.completeExceptionally(error);
        }

        /** 同一条连接上一次只能有一个在发 */
        private synchronized void send(WebSocket webSocket, String text) {
            try {
                webSocket.sendText(text, true).get(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                log.warn("dingtalk_stream_ack_failed {}", e.getClass().getSimpleName());
            }
        }

        void close() {
            WebSocket ws = socket;
            if (ws != null && !ws.isOutputClosed()) {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
            }
            if (ws != null) {
                ws.abort();
            }
            closed.complete(null);
        }

        void abort() {
            WebSocket ws = socket;
            if (ws != null) {
                ws.abort();
            }
            closed.complete(null);
        }
    }
}
