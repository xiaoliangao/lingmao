package com.lingmao.scm.security;

import com.lingmao.scm.Rfc024HttpTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class RememberLoginHttpIT extends Rfc024HttpTestSupport {
    @Autowired JwtUtil jwt;

    private OffsetDateTime expiry(long userId) {
        return jdbc.queryForObject("SELECT expires_at FROM sys_refresh_session WHERE user_id=? AND NOT revoked",
                OffsetDateTime.class, userId);
    }

    @Test void rememberedLoginAndRefreshUsePersistentCookiesWithoutExtendingExpiry() throws Exception {
        var account = account(false);
        var login = login(account, true);
        assertCookieForm(login, true);
        var expiry = expiry(account.id());
        assertThat(Duration.between(OffsetDateTime.now(), expiry).toSeconds())
                .isCloseTo(Duration.ofDays(30).toSeconds(), within(60L));
        var claims = jwt.parse(login.access());
        assertThat(Duration.between(claims.getIssuedAt().toInstant(), claims.getExpiration().toInstant()))
                .isEqualTo(Duration.ofHours(2));

        var refresh = call("POST", "/api/auth/refresh", Map.of(), null, login.cookies());
        assertThat(refresh.code()).isZero();
        assertCookieForm(refresh, true);
        assertThat(expiry(account.id())).isEqualTo(expiry);
    }

    @Test void missingAndFalseRememberMeUseSessionCookiesAcrossRotation() throws Exception {
        for (Boolean remember : new Boolean[]{null, false}) {
            var account = account(false);
            var login = login(account, remember);
            assertCookieForm(login, false);
            var expiry = expiry(account.id());
            assertThat(Duration.between(OffsetDateTime.now(), expiry).toSeconds())
                    .isCloseTo(Duration.ofHours(12).toSeconds(), within(60L));
            var refresh = call("POST", "/api/auth/refresh", Map.of(), null, login.cookies());
            assertThat(refresh.code()).isZero();
            assertCookieForm(refresh, false);
            assertThat(expiry(account.id())).isEqualTo(expiry);
        }
    }

    @Test void expiredPersistentAndSessionFamiliesRejectRefresh() throws Exception {
        for (boolean remember : new boolean[]{true, false}) {
            var account = account(false);
            var login = login(account, remember);
            jdbc.update("UPDATE sys_refresh_session SET expires_at=clock_timestamp()-interval '1 second' WHERE user_id=?", account.id());
            var refresh = call("POST", "/api/auth/refresh", Map.of(), null, login.cookies());
            assertThat(refresh.status()).isEqualTo(401);
            assertThat(refresh.code()).isEqualTo(401);
        }
    }

    @Test void switchingAccountInheritsPersistentChoiceAfterRotationAndMissingFamilyDefaultsFalse() throws Exception {
        for (boolean persistent : new boolean[]{true, false}) {
            var source = account(false); var target = account(false);
            var login = login(source, persistent);
            var refreshed = call("POST", "/api/auth/refresh", Map.of(), null, login.cookies());
            var switched = call("POST", "/api/auth/trial-accounts/" + target.id() + "/switch", Map.of(),
                    refreshed.access(), refreshed.cookies());
            assertThat(switched.code()).isZero();
            assertCookieForm(switched, persistent);
            assertThat(jdbc.queryForObject("SELECT persistent FROM sys_refresh_session WHERE user_id=?", Boolean.class, target.id()))
                    .isEqualTo(persistent);
            assertThat(get("/api/auth/me", refreshed.access()).code()).isEqualTo(401);
        }
        var source = account(false); var target = account(false);
        var login = login(source, true);
        jdbc.update("DELETE FROM sys_refresh_session WHERE user_id=?", source.id());
        var switched = call("POST", "/api/auth/trial-accounts/" + target.id() + "/switch", Map.of(), login.access(), null);
        assertThat(switched.code()).isZero();
        assertCookieForm(switched, false);
    }

    @Test void logoutStillExpiresBothCookiesAndRevokesFamily() throws Exception {
        var account = account(false); var login = login(account, true);
        var logout = call("POST", "/api/auth/logout", Map.of(), login.access(), login.cookies());
        assertThat(logout.code()).isZero();
        assertThat(logout.headers()).hasSize(2).allSatisfy(h -> assertThat(h).contains("Max-Age=0"));
        assertThat(call("POST", "/api/auth/refresh", Map.of(), null, login.cookies()).code()).isEqualTo(401);
    }
}
