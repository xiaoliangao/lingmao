package com.lingmao.scm.security;

import com.lingmao.scm.IntegrationTestConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import org.springframework.test.context.TestPropertySource;

/**
 * 试用环境的「切换账号」，走真 HTTP、真过滤器、真会话表：开着的时候，测试账号不用密码换成别的测试账号，
 * 新令牌就是那个人、旧令牌立即作废；正式账号不能切换，测试账号也换不成正式账号（管理员）
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("it")
@Import(IntegrationTestConfig.class)
@TestPropertySource(properties = "scm.trial.switch-prefix=ittrial_")
class TrialAccountSwitchIT {

    @LocalServerPort
    private int port;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JsonMapper json;
    @Autowired
    private PasswordEncoder passwords;
    @MockitoBean
    private SharedRateLimiter rateLimiter;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    record Reply(int status, JsonNode body) {
        int code() {
            return body.path("code").intValue();
        }
    }

    @AfterEach
    void close() {
        http.close();
    }

    private long user(String username, String password, String role) {
        long id = jdbc.queryForObject("""
                INSERT INTO sys_user (username, password, nickname) VALUES (?, ?, ?) RETURNING id""",
                Long.class, username, passwords.encode(password), username);
        jdbc.update("INSERT INTO sys_user_role (user_id, role_id) SELECT ?, id FROM sys_role WHERE code = ? AND NOT deleted", id, role);
        return id;
    }

    @Test
    void trialAccounts_switchWithoutPassword_oldTokenDies_formalAccountsExcluded() throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 6);
        String password = "Pw-" + UUID.randomUUID().toString().substring(0, 8);
        user("ittrial_sales_" + tag, password, "sales");
        long lead = user("ittrial_lead_" + tag, password, "sales_lead");
        String formal = "formal_" + tag;
        long formalId = user(formal, password, "sales_lead");

        String token = login("ittrial_sales_" + tag, password);
        Reply me = send(token, "GET", "/api/auth/me", null);
        assertThat(me.body().path("data").path("features").path("switchUser").booleanValue()).isTrue();

        Reply list = send(token, "GET", "/api/auth/trial-accounts", null);
        assertThat(list.code()).as(list.body().toString()).isZero();
        assertThat(list.body().path("data").findValuesAsString("username"))
                .contains("ittrial_sales_" + tag, "ittrial_lead_" + tag).doesNotContain(formal);

        Reply denied = send(token, "POST", "/api/auth/trial-accounts/" + formalId + "/switch", Map.of());
        assertThat(denied.code()).as("换不成正式账号").isEqualTo(403);

        Reply switched = send(token, "POST", "/api/auth/trial-accounts/" + lead + "/switch", Map.of());
        assertThat(switched.code()).as(switched.body().toString()).isZero();
        String leadToken = switched.body().path("data").stringValue();
        assertThat(send(leadToken, "GET", "/api/auth/me", null).body().path("data").path("username").stringValue())
                .isEqualTo("ittrial_lead_" + tag);
        assertThat(send(token, "GET", "/api/auth/me", null).code()).as("旧令牌作废").isEqualTo(401);

        String formalToken = login(formal, password);
        assertThat(send(formalToken, "GET", "/api/auth/me", null).body().path("data").path("features").path("switchUser").booleanValue())
                .as("正式账号不出入口").isFalse();
        assertThat(send(formalToken, "GET", "/api/auth/trial-accounts", null).code()).isEqualTo(403);
    }

    private String login(String username, String password) throws Exception {
        Reply login = send(null, "POST", "/api/auth/login", Map.of("username", username, "password", password));
        assertThat(login.code()).as(login.body().toString()).isZero();
        return login.body().path("data").stringValue();
    }

    private Reply send(String token, String method, String path, Object body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(30)).header("Content-Type", "application/json")
                .header("X-Requested-With", "XMLHttpRequest");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (!method.equals("GET")) {
            request.header("Idempotency-Key", UUID.randomUUID().toString());
        }
        HttpRequest.BodyPublisher publisher = body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
        HttpResponse<byte[]> response = http.send(request.method(method, publisher).build(), HttpResponse.BodyHandlers.ofByteArray());
        byte[] raw = response.body();
        return new Reply(response.statusCode(), raw.length == 0 ? json.createObjectNode() : json.readTree(raw));
    }
}
