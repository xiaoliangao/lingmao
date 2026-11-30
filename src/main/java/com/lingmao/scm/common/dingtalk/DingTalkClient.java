package com.lingmao.scm.common.dingtalk;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 钉钉企业内部应用的几个接口（RFC 019 §4、RFC 022 §3）：取 access_token、按手机号查 userid、给一个人发消息。
 * <p>
 * 参数每次从 {@link DingTalkSettingsSource} 取（管理后台填的优先，没填用部署配置的 {@code SCM_DINGTALK_*}），改了立刻生效。
 * 发消息两种：填了 AgentId 发"工作通知"（旧接口 asyncsend_v2）；没填用应用的机器人单聊发（新接口 oToMessages/batchSend，
 * robotCode 默认就是 Client ID）。Client ID、Client Secret 都有才算配好，没配好时什么都不发（{@link #configured()}）。
 * access_token 两小时有效，缓存着（换了 Client ID 或 Secret 重新取），剩不到 5 分钟时重新取；新旧接口用同一个 token。
 * <p>
 * 出错一律抛 {@link DingTalkException}：网络不通、钉钉限流、钉钉自己 5xx 是 errcode -1（发件箱会重试）；
 * 钉钉拒了的带上它的返回码和原话（不含密钥）
 */
@Component
public class DingTalkClient {

    /** 按手机号查不到人（不在这个企业、已离职） */
    private static final int USER_NOT_FOUND = 60121;
    /** 新接口（api.dingtalk.com）拒了：没有数字返回码，用 HTTP 状态 */
    private static final int REJECTED = 400;

    private final String baseUrl;
    private final String apiBaseUrl;
    private final DingTalkSettingsSource source;
    private final JsonMapper json;
    private final Clock clock;
    private final HttpClient http;

    private String token;
    private String tokenOwner;
    private Instant tokenUntil = Instant.EPOCH;

    public DingTalkClient(@Value("${scm.dingtalk.base-url:https://oapi.dingtalk.com}") String baseUrl,
                          @Value("${scm.dingtalk.api-base-url:https://api.dingtalk.com}") String apiBaseUrl,
                          DingTalkSettingsSource source, JsonMapper json, Clock clock) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.apiBaseUrl = apiBaseUrl.replaceAll("/+$", "");
        this.source = source;
        this.json = json;
        this.clock = clock;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    /** Client ID、Client Secret 都有 */
    public boolean configured() {
        return source.current().usable();
    }

    /** 管理后台保存前试一下这对 Client ID、Secret 钉钉认不认：取一个 token，不缓存 */
    public void check(DingTalkSettings settings) {
        fetchToken(settings);
    }

    /** 按手机号查钉钉 userid；钉钉里没这个人返回 null */
    public String userIdByMobile(String mobile) {
        JsonNode body = post("/topapi/v2/user/getbymobile", Map.of("mobile", mobile), true);
        return body.path("result").path("userid").asString(null);
    }

    /**
     * 发一条消息给一个人。url 不是 null 时是卡片（下面一个按钮，点了打开 url），否则是一段 markdown。
     * 钉钉收了就算成功（它是异步发的，送没送到另查，一期不查）
     */
    public void send(String userId, String title, String markdown, String buttonTitle, String url) {
        DingTalkSettings s = source.current();
        if (s.workNotice()) {
            Map<String, Object> msg = new LinkedHashMap<>();
            if (url != null) {
                msg.put("msgtype", "action_card");
                msg.put("action_card", Map.of("title", title, "markdown", markdown, "single_title", buttonTitle, "single_url", url));
            } else {
                msg.put("msgtype", "markdown");
                msg.put("markdown", Map.of("title", title, "text", markdown));
            }
            post("/topapi/message/corpconversation/asyncsend_v2", Map.of("agent_id", s.agentId(), "userid_list", userId, "msg", msg), false);
            return;
        }
        Map<String, Object> param = new LinkedHashMap<>();
        param.put("title", title);
        param.put("text", markdown);
        if (url != null) {
            param.put("singleTitle", buttonTitle);
            param.put("singleURL", url);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("robotCode", s.robotCode());
        payload.put("userIds", List.of(userId));
        payload.put("msgKey", url != null ? "sampleActionCard" : "sampleMarkdown");
        payload.put("msgParam", json.writeValueAsString(param));
        JsonNode body = postApi("/v1.0/robot/oToMessages/batchSend", payload);
        if (contains(body.path("invalidStaffIdList"), userId)) {
            throw new DingTalkException(REJECTED, "钉钉说这个人收不到机器人的消息：不在应用的可见范围里，或者已经离职");
        }
        if (contains(body.path("flowControlledStaffIdList"), userId)) {
            throw new DingTalkException(-1, "钉钉限流了，稍后重发");
        }
    }

    private static boolean contains(JsonNode list, String userId) {
        for (JsonNode n : list) {
            if (userId.equals(n.asString(""))) {
                return true;
            }
        }
        return false;
    }

    private synchronized String token() {
        DingTalkSettings s = source.current();
        String owner = s.clientId() + ":" + Integer.toHexString(s.clientSecret().hashCode());
        Instant now = clock.instant();
        if (token != null && owner.equals(tokenOwner) && now.isBefore(tokenUntil.minus(Duration.ofMinutes(5)))) {
            return token;
        }
        JsonNode body = fetchToken(s);
        token = body.path("access_token").asString();
        tokenOwner = owner;
        tokenUntil = now.plusSeconds(body.path("expires_in").asLong(7200));
        return token;
    }

    private JsonNode fetchToken(DingTalkSettings s) {
        String url = baseUrl + "/gettoken?appkey=" + enc(s.clientId()) + "&appsecret=" + enc(s.clientSecret());
        JsonNode body = call(HttpRequest.newBuilder(URI.create(url)).GET());
        if (body.path("access_token").asString("").isBlank()) {
            throw new DingTalkException(-1, "钉钉没给 access_token");   // 不缓存空的（agy T-e19e38 #12）
        }
        return body;
    }

    private synchronized void dropToken() {
        token = null;
    }

    /** 新接口（api.dingtalk.com）：token 放请求头；出错回 HTTP 4xx/5xx + {code, message} */
    private JsonNode postApi(String path, Map<String, ?> payload) {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(apiBaseUrl + path))
                .header("Content-Type", "application/json;charset=utf-8")
                .header("x-acs-dingtalk-access-token", token())
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        HttpResponse<String> res = exchange(req);
        JsonNode body = parse(res.body());
        int status = res.statusCode();
        if (status == 200) {
            return body;
        }
        String said = body.path("code").asString("") + (body.path("message").asString("").isEmpty() ? "" : "：" + body.path("message").asString(""));
        if (status == 401) {
            dropToken();
            throw new DingTalkException(-1, "钉钉的 token 失效了，下次重新取");
        }
        if (status == 429 || status >= 500) {
            throw new DingTalkException(-1, "钉钉暂时不可用（HTTP " + status + "）" + said);
        }
        throw new DingTalkException(REJECTED, said.isEmpty() ? "HTTP " + status : said);
    }

    private JsonNode post(String path, Map<String, ?> payload, boolean notFoundIsEmpty) {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseUrl + path + "?access_token=" + enc(token())))
                .header("Content-Type", "application/json;charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        try {
            return call(req);
        } catch (DingTalkException e) {
            if (notFoundIsEmpty && e.errcode() == USER_NOT_FOUND) {
                return json.createObjectNode();
            }
            if (e.errcode() == 40014 || e.errcode() == 42001) {
                // token 失效了（被别处重新取过）：下次重新取
                dropToken();
            }
            throw e;
        }
    }

    private JsonNode call(HttpRequest.Builder req) {
        HttpResponse<String> res = exchange(req);
        if (res.statusCode() != 200) {
            throw new DingTalkException(-1, "钉钉返回 HTTP " + res.statusCode());
        }
        JsonNode body = parse(res.body());
        int errcode = body.path("errcode").asInt(0);
        if (errcode != 0) {
            throw new DingTalkException(errcode, body.path("errmsg").asString(""));
        }
        return body;
    }

    private HttpResponse<String> exchange(HttpRequest.Builder req) {
        try {
            return http.send(req.timeout(Duration.ofSeconds(8)).build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new DingTalkException(-1, "连不上钉钉：" + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DingTalkException(-1, "发送被中断");
        }
    }

    private JsonNode parse(String text) {
        try {
            return json.readTree(text);
        } catch (RuntimeException e) {
            // 代理、防火墙拦了钉钉的域名会回 200 的网页：按发送失败算，不成 500（#12）
            throw new DingTalkException(-1, "钉钉返回的不是 JSON");
        }
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    /** 钉钉报错：errcode -1 是网络、HTTP 层的；别的是钉钉的返回码 */
    public static final class DingTalkException extends RuntimeException {
        private final int errcode;

        public DingTalkException(int errcode, String errmsg) {
            super(errcode == -1 ? errmsg : "钉钉报错 " + errcode + "：" + errmsg);
            this.errcode = errcode;
        }

        public int errcode() {
            return errcode;
        }
    }
}
