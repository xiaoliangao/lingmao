package com.lingmao.scm.security;

import com.lingmao.scm.common.scope.DeploymentNamespace;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RefreshSessionServiceTest {
    @Mock JdbcTemplate jdbc;
    @Mock DeploymentNamespace namespace;
    @Mock LoginSessionStore sessions;
    @Mock JwtUtil jwt;
    @Mock Claims claims;
    RefreshSessionService service;
    static final Instant NOW = Instant.parse("2026-12-04T12:00:00Z");
    static final String JTI = UUID.randomUUID().toString();

    @BeforeEach void setUp() {
        service = new RefreshSessionService(jdbc, namespace, sessions, jwt, Clock.fixed(NOW, ZoneOffset.UTC),
                Base64.getEncoder().encodeToString(new byte[32]), Duration.ofDays(5), Duration.ofHours(3));
    }

    private void registeredAccess() {
        when(jwt.parse("access")).thenReturn(claims);
        when(claims.getId()).thenReturn(JTI);
        when(claims.getIssuedAt()).thenReturn(Date.from(NOW));
        when(sessions.getUserId(JTI)).thenReturn(8L);
        when(jdbc.queryForList(anyString(), eq(Long.class), eq(8L))).thenReturn(List.of(2L));
    }

    @Test void persistentIssueUsesConfiguredTtl() {
        registeredAccess();
        assertThat(service.issue("access", true).maxAgeSeconds()).isEqualTo(Duration.ofDays(5).toSeconds());
        verify(jdbc).update(contains("INSERT INTO sys_refresh_session"), any(), any(), eq(8L), eq(2L),
                any(), any(), any(), eq(UUID.fromString(JTI)), eq(LoginSessionStore.at(NOW)),
                eq(LoginSessionStore.at(NOW.plus(Duration.ofDays(5)))), eq(true));
    }

    @Test void sessionIssueHasNoCookieMaxAgeAndUsesConfiguredTtl() {
        registeredAccess();
        assertThat(service.issue("access", false).maxAgeSeconds()).isNull();
        verify(jdbc).update(contains("INSERT INTO sys_refresh_session"), any(), any(), eq(8L), eq(2L),
                any(), any(), any(), eq(UUID.fromString(JTI)), eq(LoginSessionStore.at(NOW)),
                eq(LoginSessionStore.at(NOW.plus(Duration.ofHours(3)))), eq(false));
    }

    @Test void missingFamilyDefaultsToSessionCookie() {
        assertThat(service.isPersistent(JTI)).isFalse();
    }
}
