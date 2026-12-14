package com.lingmao.scm.common.dingtalk;

import com.lingmao.scm.common.http.BoundedHttp;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 钉钉企业内部应用的几个接口（RFC 019 §4、RFC 022 §3）：取 access_token、列应用通讯录范围里的人、给一个人发消息。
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
    static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;

    /** 查不到这个人（已离职） */
    private static final int USER_NOT_FOUND = 60121;
    /** 列通讯录的上限：防着部门树有环、或者企业太大一次拉不完 */
    private static final int MAX_DEPTS = 3000;
    private static final int MAX_MEMBERS = 20000;
    /** 钉钉没开权限的报错里带着权限码，翻成开发者后台里的叫法 */
    private static final Pattern SCOPE = Pattern.compile("qyapi_[a-z_]+");
    private static final Map<String, String> SCOPE_NAMES = Map.of(
            "qyapi_get_department_list", "通讯录部门信息读权限",
            "qyapi_get_department_member", "通讯录部门成员读权限",
            "qyapi_get_member", "成员信息读权限");
    /** 新接口（api.dingtalk.com）拒了：没有数字返回码，用 HTTP 状态 */
    private static final int REJECTED = 400;
    /** 钉钉拒了、话是我们写的（没开权限、通讯录太大）：不重试，消息前面不加"钉钉报错 xx" */
    public static final int EXPLAINED = -2;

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

    /** 应用通讯录范围里的一个人：钉钉 userid、钉钉里的名字、在哪几个部门（根部门不写） */
    public record Member(String userId, String name, List<String> depts) {
    }

    /**
     * 应用通讯录范围里的所有人（RFC 022 §3.1，按名字对应系统用户用）：{@code auth/scopes} 给的部门连同下面各级子部门的成员，
     * 加上单独授权的人。一个人在几个部门只算一个。要三个权限：通讯录部门信息读（列子部门）、通讯录部门成员读（列部门成员）、
     * 成员信息读（单独授权的人）；没开的抛 {@link DingTalkException}，话里写是哪个权限
     */
    public List<Member> members() {
        try {
            return listMembers();
        } catch (DingTalkException e) {
            throw explainScope(e);
        }
    }

    private List<Member> listMembers() {
        JsonNode org = get("/auth/scopes").path("auth_org_scopes");
        Map<String, Member> out = new LinkedHashMap<>();
        Map<Long, String> deptNames = new HashMap<>();
        Set<Long> seen = new HashSet<>();
        Deque<Long> queue = new ArrayDeque<>();
        org.path("authed_dept").forEach(d -> queue.add(d.asLong()));
        while (!queue.isEmpty()) {
            long dept = queue.poll();
            if (!seen.add(dept)) {
                continue;
            }
            if (seen.size() > MAX_DEPTS) {
                throw new DingTalkException(EXPLAINED, "应用通讯录范围里的部门超过 " + MAX_DEPTS + " 个，按名字对应只支持这么多");
            }
            for (JsonNode c : post("/topapi/v2/department/listsub", Map.of("dept_id", dept), false).path("result")) {
                long id = c.path("dept_id").asLong();
                deptNames.put(id, c.path("name").asString(""));
                queue.add(id);
            }
            long cursor = 0;
            while (cursor >= 0) {
                JsonNode r = post("/topapi/user/listsimple", Map.of("dept_id", dept, "cursor", cursor, "size", 100), false).path("result");
                for (JsonNode u : r.path("list")) {
                    add(out, u.path("userid").asString(""), u.path("name").asString(""), deptNames.get(dept));
                }
                cursor = r.path("has_more").asBoolean(false) ? r.path("next_cursor").asLong(-1) : -1;
                if (out.size() > MAX_MEMBERS) {
                    throw new DingTalkException(EXPLAINED, "应用通讯录范围里的人超过 " + MAX_MEMBERS + " 个，按名字对应只支持这么多");
                }
            }
        }
        for (JsonNode u : org.path("authed_user")) {
            String id = u.asString("");
            if (!id.isEmpty() && !out.containsKey(id)) {
                String name = post("/topapi/v2/user/get", Map.of("userid", id), true).path("result").path("name").asString("");
                add(out, id, name, null);
            }
        }
        return new ArrayList<>(out.values());
    }

    private static void add(Map<String, Member> out, String userId, String name, String dept) {
        if (userId.isEmpty()) {
            return;
        }
        Member had = out.get(userId);
        List<String> depts = new ArrayList<>(had == null ? List.of() : had.depts());
        if (dept != null && !dept.isEmpty() && !depts.contains(dept)) {
            depts.add(dept);
        }
        out.put(userId, new Member(userId, had == null || had.name().isEmpty() ? name : had.name(), List.copyOf(depts)));
    }

    /** 没开权限（钉钉的 88 / 60011，话里带权限码）：说成"开发者后台 › 权限管理 开通「xx」"；别的原样 */
    static DingTalkException explainScope(DingTalkException e) {
        String msg = e.getMessage() == null ? "" : e.getMessage();
        if (!msg.contains("60011") && !msg.contains("尚未开通")) {
            return e;
        }
        Matcher m = SCOPE.matcher(msg);
        List<String> need = new ArrayList<>();
        while (m.find()) {
            String code = m.group();
            String named = SCOPE_NAMES.getOrDefault(code, code) + "（" + code + "）";
            if (!need.contains(named)) {
                need.add(named);
            }
        }
        return new DingTalkException(EXPLAINED, "钉钉应用没开通" + (need.isEmpty() ? "通讯录权限" : "「" + String.join("」「", need) + "」")
                + "：钉钉开发者后台 › 应用 › 权限管理 里开通，通讯录权限范围选要收消息的人所在的部门");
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

    // ---- 机器人私聊（RFC 035）----

    /** AI 卡片的状态（钉钉 flowStatus）：处理中、出字中、完成、失败 */
    public static final String CARD_PROCESSING = "1";
    public static final String CARD_INPUTING = "2";
    public static final String CARD_FINISHED = "3";
    public static final String CARD_FAILED = "5";
    /** AI 卡片模板里放正文的键 */
    public static final String CARD_CONTENT_KEY = "msgContent";

    /**
     * 在机器人和 staffId 的私聊里投一张卡片（{@code /v1.0/card/instances/createAndDeliver}），outTrackId 是我们起的卡片编号。
     * 钉钉说没投到（deliverResults 里 success=false）也抛 {@link DingTalkException}
     */
    public void createCard(String templateId, String outTrackId, String staffId, Map<String, String> cardData) {
        DingTalkSettings s = source.current();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("cardTemplateId", templateId);
        payload.put("outTrackId", outTrackId);
        payload.put("callbackType", "STREAM");
        payload.put("cardData", Map.of("cardParamMap", cardData));
        payload.put("openSpaceId", "dtv1.card//IM_ROBOT." + staffId);
        payload.put("imRobotOpenSpaceModel", Map.of("supportForward", true));
        payload.put("imRobotOpenDeliverModel", Map.of("spaceType", "IM_ROBOT", "robotCode", s.robotCode()));
        payload.put("userIdType", 1);
        JsonNode body = postApi("/v1.0/card/instances/createAndDeliver", payload);
        for (JsonNode r : body.path("result").path("deliverResults")) {
            if (!r.path("success").asBoolean(true)) {
                throw new DingTalkException(REJECTED, "卡片没投到：" + r.path("errorMsg").asString(""));
            }
        }
    }

    /** 改卡片上的数据（{@code PUT /v1.0/card/instances}），只改给出的键 */
    public void updateCard(String outTrackId, Map<String, String> cardData) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("outTrackId", outTrackId);
        payload.put("cardData", Map.of("cardParamMap", cardData));
        payload.put("cardUpdateOptions", Map.of("updateCardDataByKey", true));
        callApi("PUT", "/v1.0/card/instances", payload);
    }

    /** AI 卡片流式出字（{@code PUT /v1.0/card/streaming}）：每次给全文；finalize 是最后一次 */
    public void streamCard(String outTrackId, String content, boolean finalize) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("outTrackId", outTrackId);
        payload.put("guid", java.util.UUID.randomUUID().toString());
        payload.put("key", CARD_CONTENT_KEY);
        payload.put("content", content);
        payload.put("isFull", true);
        payload.put("isFinalize", finalize);
        payload.put("isError", false);
        callApi("PUT", "/v1.0/card/streaming", payload);
    }

    /**
     * 回私聊（用收到的消息里带的 sessionWebhook，不要 token）：发一段 markdown。
     * 地址只认钉钉自己的（https://oapi.dingtalk.com/ 开头），别的不发
     */
    public void replySession(String webhook, String title, String markdown) {
        if (webhook == null || !webhook.startsWith(baseUrl + "/robot/sendBySession")) {
            throw new DingTalkException(REJECTED, "回复地址不是钉钉的");
        }
        Map<String, Object> payload = Map.of("msgtype", "markdown", "markdown", Map.of("title", title, "text", markdown));
        call(HttpRequest.newBuilder(URI.create(webhook))
                .header("Content-Type", "application/json;charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))));
    }

    /**
     * Stream 模式换连接地址（{@code POST /v1.0/gateway/connections/open}）：只订机器人收消息。
     * 返回 wss 地址（已经带上 ticket）
     */
    public URI openStream(String topic) {
        DingTalkSettings s = source.current();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("clientId", s.clientId());
        payload.put("clientSecret", s.clientSecret());
        payload.put("subscriptions", List.of(Map.of("type", "CALLBACK", "topic", topic)));
        payload.put("ua", "scm-stream/1.0");
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(apiBaseUrl + "/v1.0/gateway/connections/open"))
                .header("Content-Type", "application/json;charset=utf-8")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        BoundedHttp.Response res = exchange(req);
        JsonNode body = parse(res.body());
        String endpoint = body.path("endpoint").asString("");
        String ticket = body.path("ticket").asString("");
        if (res.statusCode() != 200 || endpoint.isEmpty() || ticket.isEmpty()) {
            String said = body.path("message").asString("");
            if (res.statusCode() == 429 || res.statusCode() >= 500) {
                throw new DingTalkException(-1, "钉钉暂时不可用（HTTP " + res.statusCode() + "）");
            }
            throw new DingTalkException(EXPLAINED, "钉钉不给 Stream 连接" + (said.isEmpty() ? "（HTTP " + res.statusCode() + "）" : "：" + said)
                    + "。看 Client ID、Secret 对不对，机器人的消息接收模式是不是 Stream 模式");
        }
        return URI.create(endpoint + (endpoint.contains("?") ? "&" : "?") + "ticket=" + enc(ticket));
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
        return callApi("POST", path, payload);
    }

    private JsonNode callApi(String method, String path, Map<String, ?> payload) {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(apiBaseUrl + path))
                .header("Content-Type", "application/json;charset=utf-8")
                .header("x-acs-dingtalk-access-token", token())
                .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        BoundedHttp.Response res = exchange(req);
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

    private JsonNode get(String path) {
        try {
            return call(HttpRequest.newBuilder(URI.create(baseUrl + path + "?access_token=" + enc(token()))).GET());
        } catch (DingTalkException e) {
            if (e.errcode() == 40014 || e.errcode() == 42001) {
                dropToken();
            }
            throw e;
        }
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
        BoundedHttp.Response res = exchange(req);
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

    private BoundedHttp.Response exchange(HttpRequest.Builder req) {
        try {
            return BoundedHttp.send(http, req.timeout(Duration.ofSeconds(8)).build(), MAX_RESPONSE_BYTES);
        } catch (BoundedHttp.TooLarge e) {
            throw new DingTalkException(-1, "钉钉返回的内容过大，请稍后重试");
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

    /** 钉钉报错：errcode -1 是网络、HTTP 层的（会重试），{@link #EXPLAINED} 是我们说清楚了的；别的是钉钉的返回码 */
    public static final class DingTalkException extends RuntimeException {
        private final int errcode;

        public DingTalkException(int errcode, String errmsg) {
            super(errcode < 0 ? errmsg : "钉钉报错 " + errcode + "：" + errmsg);
            this.errcode = errcode;
        }

        public int errcode() {
            return errcode;
        }
    }
}
