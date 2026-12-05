package com.lingmao.scm;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** RFC 024 真 TCP / Cookie 测试共用同一 Spring context，只连 scm_test；临时数据测后物理删除。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "scm.trial.switch-prefix=rfc024_")
@ActiveProfiles("it")
@Import(IntegrationTestConfig.class)
public abstract class Rfc024HttpTestSupport {
    @LocalServerPort int port;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected PasswordEncoder passwords;
    @Autowired protected JsonMapper json;
    protected final Deque<Runnable> cleanups = new ArrayDeque<>();
    HttpClient client;
    private static final String PASSWORD = "RFC024-Test-Pass-123";

    @BeforeEach void openClient() { client = HttpClient.newHttpClient(); }
    @AfterEach void cleanFixtures() {
        try { while (!cleanups.isEmpty()) cleanups.pop().run(); }
        finally { client.close(); }
    }

    protected static String tag() { return UUID.randomUUID().toString().replace("-", "").substring(0, 12); }

    protected record Account(long id, String name) { }

    protected Account account(boolean admin) {
        String name = "rfc024_" + tag();
        long id = jdbc.queryForObject("INSERT INTO sys_user(username,password,nickname,product_lines) VALUES (?,?,?,'{APPAREL}') RETURNING id",
                Long.class, name, passwords.encode(PASSWORD), name);
        cleanups.push(() -> {
            jdbc.update("DELETE FROM sys_refresh_session WHERE user_id=?", id);
            jdbc.update("DELETE FROM sys_login_session WHERE user_id=?", id);
            jdbc.update("DELETE FROM sys_user_role WHERE user_id=?", id);
            jdbc.update("DELETE FROM sys_outbox WHERE actor_user_id=?", id);
            jdbc.update("DELETE FROM sys_user WHERE id=?", id);
        });
        if (admin) jdbc.update("INSERT INTO sys_user_role(user_id,role_id) SELECT ?,id FROM sys_role WHERE code='admin' AND NOT deleted", id);
        return new Account(id, name);
    }

    protected long role(boolean allBusiness) {
        long id = jdbc.queryForObject("INSERT INTO sys_role(code,name,all_business) VALUES (?, ?, ?) RETURNING id",
                Long.class, "rfc024_" + tag(), "测试角色", allBusiness);
        cleanups.push(() -> deleteRole(id));
        return id;
    }

    protected void deleteRole(long id) {
        jdbc.update("DELETE FROM sys_role_menu WHERE role_id=?", id);
        jdbc.update("DELETE FROM sys_user_role WHERE role_id=?", id);
        jdbc.update("DELETE FROM sys_role WHERE id=?", id);
    }

    protected Reply login(Account account, Boolean rememberMe) throws Exception {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("username", account.name()); body.put("password", PASSWORD);
        if (rememberMe != null) body.put("rememberMe", rememberMe);
        Reply reply = call("POST", "/api/auth/login", body, null, null);
        assertThat(reply.code()).as("real login").isZero();
        return reply;
    }

    protected Reply call(String method, String path, Object body, String access, String cookies) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15)).header("X-Requested-With", "XMLHttpRequest");
        if (access != null) builder.header("Authorization", "Bearer " + access);
        if (cookies != null && !cookies.isEmpty()) builder.header("Cookie", cookies);
        if (body != null) builder.header("Content-Type", "application/json");
        var response = client.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
        var headers = response.headers().allValues("Set-Cookie");
        return new Reply(response.statusCode(), json.readTree(response.body()), headers,
                String.join("; ", headers.stream().map(h -> h.split(";", 2)[0]).toList()));
    }

    protected Reply get(String path, String access) throws Exception { return call("GET", path, null, access, null); }

    protected record Reply(int status, JsonNode body, List<String> headers, String cookies) {
        public int code() { return body.path("code").intValue(); }
        public JsonNode data() { return body.path("data"); }
        public String access() { return data().stringValue(); }
    }

    protected void assertCookieForm(Reply reply, boolean persistent) {
        assertThat(reply.headers()).hasSize(2);
        for (String cookie : reply.headers()) {
            assertThat(cookie).contains("HttpOnly", "SameSite=Strict", "Path=/api/auth");
            if (persistent) {
                long seconds = Long.parseLong(cookie.split("Max-Age=", 2)[1].split(";", 2)[0]);
                assertThat(seconds).isBetween(Duration.ofDays(30).toSeconds() - 60, Duration.ofDays(30).toSeconds() + 60);
            } else {
                assertThat(cookie).doesNotContain("Max-Age", "Expires");
            }
        }
    }
}
