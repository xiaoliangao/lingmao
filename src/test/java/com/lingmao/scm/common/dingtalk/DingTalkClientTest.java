package com.lingmao.scm.common.dingtalk;

import com.lingmao.scm.common.dingtalk.DingTalkClient.DingTalkException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 钉钉的几个接口（RFC 019 §4、RFC 022 §3）：本机起一个假的钉钉，看请求发得对不对、错误怎么报 */
class DingTalkClientTest {

    private HttpServer server;
    private final AtomicInteger tokenCalls = new AtomicInteger();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private volatile String sendReply = "{\"errcode\":0,\"task_id\":1}";
    private final List<String> robotBodies = new CopyOnWriteArrayList<>();
    private volatile int robotStatus = 200;
    private volatile String robotReply = "{\"processQueryKey\":\"q1\",\"invalidStaffIdList\":[],\"flowControlledStaffIdList\":[]}";
    private volatile DingTalkSettings settings = new DingTalkSettings("key", "secret", 123L, null);
    /** 列部门成员时钉钉回的（null 是正常列） */
    private volatile String memberError;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gettoken", ex -> {
            tokenCalls.incrementAndGet();
            reply(ex, "{\"errcode\":0,\"access_token\":\"tk" + tokenCalls.get() + "\",\"expires_in\":7200}");
        });
        // 假的通讯录：根部门 1 下面生产部 2、采购部 3；张三在根部门和生产部都有（算一个），采购部还有一个同名的张三；
        // 根部门的成员分两页；赵六是单独授权的
        server.createContext("/auth/scopes", ex -> reply(ex,
                "{\"errcode\":0,\"auth_org_scopes\":{\"authed_dept\":[1],\"authed_user\":[\"u9\",\"u1\"]}}"));
        server.createContext("/topapi/v2/department/listsub", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            reply(ex, body.contains("\"dept_id\":1") ? "{\"errcode\":0,\"result\":[{\"dept_id\":2,\"name\":\"生产部\"},{\"dept_id\":3,\"name\":\"采购部\"}]}"
                    : "{\"errcode\":0,\"result\":[]}");
        });
        server.createContext("/topapi/user/listsimple", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (memberError != null) {
                reply(ex, memberError);
            } else if (body.contains("\"dept_id\":1") && body.contains("\"cursor\":0")) {
                reply(ex, "{\"errcode\":0,\"result\":{\"has_more\":true,\"next_cursor\":1,\"list\":[{\"userid\":\"u1\",\"name\":\"张三\"}]}}");
            } else if (body.contains("\"dept_id\":1")) {
                reply(ex, "{\"errcode\":0,\"result\":{\"has_more\":false,\"list\":[{\"userid\":\"u2\",\"name\":\"李四\"}]}}");
            } else if (body.contains("\"dept_id\":2")) {
                reply(ex, "{\"errcode\":0,\"result\":{\"has_more\":false,\"list\":[{\"userid\":\"u1\",\"name\":\"张三\"},{\"userid\":\"u3\",\"name\":\"王五\"}]}}");
            } else {
                reply(ex, "{\"errcode\":0,\"result\":{\"has_more\":false,\"list\":[{\"userid\":\"u4\",\"name\":\"张三\"}]}}");
            }
        });
        server.createContext("/topapi/v2/user/get", ex -> reply(ex, "{\"errcode\":0,\"result\":{\"userid\":\"u9\",\"name\":\"赵六\"}}"));
        server.createContext("/topapi/message/corpconversation/asyncsend_v2", ex -> {
            bodies.add(ex.getRequestURI().getQuery() + " " + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            reply(ex, sendReply);
        });
        server.createContext("/v1.0/robot/oToMessages/batchSend", ex -> {
            robotBodies.add(ex.getRequestHeaders().getFirst("x-acs-dingtalk-access-token") + " "
                    + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] b = robotReply.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(robotStatus, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static void reply(com.sun.net.httpserver.HttpExchange ex, String json) throws IOException {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private DingTalkClient client(Long agentId) {
        settings = new DingTalkSettings("key", "secret", agentId, null);
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        return new DingTalkClient(base, base, () -> settings, JsonMapper.builder().build(),
                Clock.fixed(Instant.parse("2026-11-27T01:00:00Z"), ZoneId.of("Asia/Shanghai")));
    }

    /** 规则：Client ID、Secret 都有就算配好（没 AgentId 用机器人发）；参数每次现取，改了立刻生效 */
    @Test
    void configuredNeedsIdAndSecret() {
        DingTalkClient c = client(null);
        assertThat(c.configured()).isTrue();
        settings = new DingTalkSettings("key", "", null, null);
        assertThat(c.configured()).isFalse();
        settings = new DingTalkSettings(null, "secret", 1L, null);
        assertThat(c.configured()).isFalse();
    }

    /**
     * 规则（RFC 022 §3.1）：应用通讯录范围里的人 = 授权部门连同各级子部门的成员（分页拉完）+ 单独授权的人；
     * 一个人在几个部门只算一个、部门合在一起（根部门不写）；token 取一次缓存着
     */
    @Test
    void members_walkDepartments() {
        DingTalkClient c = client(null);
        assertThat(c.members()).containsExactly(
                new DingTalkClient.Member("u1", "张三", List.of("生产部")),
                new DingTalkClient.Member("u2", "李四", List.of()),
                new DingTalkClient.Member("u3", "王五", List.of("生产部")),
                new DingTalkClient.Member("u4", "张三", List.of("采购部")),
                new DingTalkClient.Member("u9", "赵六", List.of()));
        assertThat(tokenCalls.get()).isEqualTo(1);
    }

    /** 规则：没开通讯录权限（钉钉回 88 / 60011 带权限码）说成开发者后台里的叫法，不带"钉钉报错 88"，不算临时问题 */
    @Test
    void members_missingScope_explained() {
        memberError = "{\"errcode\":88,\"errmsg\":\"ding talk error[subcode=60011,submsg=应用尚未开通所需的权限：[qyapi_get_department_member]，"
                + "点击链接申请并开通即可, {requiredScopes=[qyapi_get_department_member]}]\"}";
        assertThatThrownBy(() -> client(null).members()).isInstanceOfSatisfying(DingTalkException.class, e -> {
            assertThat(e.errcode()).isEqualTo(DingTalkClient.EXPLAINED);
            assertThat(e.getMessage()).startsWith("钉钉应用没开通「通讯录部门成员读权限（qyapi_get_department_member）」")
                    .contains("权限管理").doesNotContain("钉钉报错");
        });
    }

    /** 规则：带链接发卡片（按钮打开链接），带 token 和 agent_id；钉钉报错带上 errcode */
    @Test
    void send_actionCard_andErrors() {
        DingTalkClient c = client(123L);
        c.send("u1", "需求订单被驳回", "#### 需求订单 DD1 被驳回", "打开", "https://scm.example.com/mobile-todo/1?type=ORDER");
        assertThat(bodies).singleElement().satisfies(b -> {
            assertThat(b).startsWith("access_token=tk1 ");
            assertThat(b).contains("\"agent_id\":123", "\"userid_list\":\"u1\"", "\"msgtype\":\"action_card\"",
                    "\"single_url\":\"https://scm.example.com/mobile-todo/1?type=ORDER\"");
        });

        c.send("u1", "测试", "正文", "打开", null);
        assertThat(bodies.get(1)).contains("\"msgtype\":\"markdown\"").doesNotContain("action_card");

        sendReply = "{\"errcode\":88,\"errmsg\":\"no permission\"}";
        assertThatThrownBy(() -> c.send("u1", "t", "m", "打开", null))
                .isInstanceOfSatisfying(DingTalkException.class, e -> assertThat(e.errcode()).isEqualTo(88));

        // token 失效：这次报错，下次重新取
        sendReply = "{\"errcode\":42001,\"errmsg\":\"expired\"}";
        assertThatThrownBy(() -> c.send("u1", "t", "m", "打开", null)).isInstanceOf(DingTalkException.class);
        sendReply = "{\"errcode\":0}";
        c.send("u1", "t", "m", "打开", null);
        assertThat(tokenCalls.get()).isEqualTo(2);
    }

    @Test
    void oversizedDirectoryOrErrorIsControlled() {
        DingTalkClient c = client(null);
        memberError = "x".repeat(DingTalkClient.MAX_RESPONSE_BYTES + 1);
        assertThatThrownBy(c::members).isInstanceOf(DingTalkException.class).hasMessageContaining("过大");
        robotStatus = 502;
        robotReply = "x".repeat(64 * 1024 + 1);
        assertThatThrownBy(() -> c.send("u1", "标题", "内容", "打开", null))
                .isInstanceOf(DingTalkException.class).hasMessageContaining("过大");
    }

    /** 规则：连不上是 errcode -1（发件箱按临时问题重试） */
    @Test
    void unreachable_isMinusOne() {
        DingTalkClient c = new DingTalkClient("http://127.0.0.1:1", "http://127.0.0.1:1", () -> settings, JsonMapper.builder().build(),
                Clock.systemUTC());
        assertThatThrownBy(c::members)
                .isInstanceOfSatisfying(DingTalkException.class, e -> assertThat(e.errcode()).isEqualTo(-1));
    }

    /** 规则（RFC 022 §3）：没填 AgentId 用机器人单聊：token 放请求头，robotCode 默认是 Client ID，卡片带按钮；钉钉拒了带原话，限流算临时问题 */
    @Test
    void robot_send_andErrors() {
        DingTalkClient c = client(null);
        c.send("u1", "需求订单被驳回", "#### DD1 被驳回", "打开", "https://scm.example.com/mobile-todo");
        assertThat(robotBodies).singleElement().satisfies(b -> {
            assertThat(b).startsWith("tk1 ");
            assertThat(b).contains("\"robotCode\":\"key\"", "\"userIds\":[\"u1\"]", "\"msgKey\":\"sampleActionCard\"", "singleURL");
        });
        assertThat(bodies).isEmpty();

        c.send("u1", "测试", "正文", "打开", null);
        assertThat(robotBodies.get(1)).contains("\"msgKey\":\"sampleMarkdown\"").doesNotContain("singleURL");

        robotReply = "{\"processQueryKey\":\"q\",\"invalidStaffIdList\":[\"u1\"]}";
        assertThatThrownBy(() -> c.send("u1", "t", "m", "打开", null))
                .isInstanceOfSatisfying(DingTalkException.class, e -> assertThat(e.errcode()).isEqualTo(400));

        robotReply = "{\"processQueryKey\":\"q\",\"flowControlledStaffIdList\":[\"u1\"]}";
        assertThatThrownBy(() -> c.send("u1", "t", "m", "打开", null))
                .isInstanceOfSatisfying(DingTalkException.class, e -> assertThat(e.errcode()).isEqualTo(-1));

        robotStatus = 403;
        robotReply = "{\"code\":\"Forbidden.AccessDenied.AccessTokenPermissionDenied\",\"message\":\"没有调用该接口的权限\"}";
        assertThatThrownBy(() -> c.send("u1", "t", "m", "打开", null))
                .isInstanceOfSatisfying(DingTalkException.class, e -> {
                    assertThat(e.errcode()).isEqualTo(400);
                    assertThat(e.getMessage()).contains("没有调用该接口的权限");
                });

        // 换了一对 Client ID、Secret：重新取 token
        robotStatus = 200;
        robotReply = "{\"processQueryKey\":\"q\"}";
        settings = new DingTalkSettings("key2", "secret2", null, "robot9");
        c.send("u1", "t", "m", "打开", null);
        assertThat(robotBodies.getLast()).startsWith("tk2 ").contains("\"robotCode\":\"robot9\"");
    }
}
