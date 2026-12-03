package com.lingmao.scm.module.system.controller;

import com.lingmao.scm.module.system.dto.AuthTokens;
import com.lingmao.scm.module.system.service.AuthService;
import com.lingmao.scm.module.system.service.TrialAccountService;
import com.lingmao.scm.security.LoginUser;
import com.lingmao.scm.security.SessionCookies;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.test.context.TestSecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@WebMvcTest(TrialAccountController.class)
@AutoConfigureMockMvc(addFilters = false)
class TrialAccountControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TrialAccountService trialAccounts;

    @MockitoBean
    private AuthService authService;

    @MockitoBean
    private SessionCookies cookies;

    /** 规则：切换成功和登录一样——新会话写进 Cookie、token 放 data，旧的刷新会话按 Cookie 撤掉 */
    @Test
    void switch_ok_writesNewSessionAndRevokesOld() throws Exception {
        TestSecurityContextHolder.setAuthentication(
                new UsernamePasswordAuthenticationToken(new LoginUser(1L, "jti-1"), null, List.of()));
        AuthTokens tokens = new AuthTokens("token-for-5", "synthetic-refresh", "synthetic-browser", 604800);
        when(trialAccounts.switchTo(any(), eq(5L))).thenReturn(tokens);
        when(cookies.read(any(), eq(SessionCookies.REFRESH))).thenReturn("old-refresh");
        when(cookies.read(any(), eq(SessionCookies.BROWSER))).thenReturn("old-browser");

        mockMvc.perform(post("/api/auth/trial-accounts/5/switch"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").value("token-for-5"));

        verify(cookies).requireRefreshHeader(any());
        verify(authService).revokeRefresh("old-refresh", "old-browser");
        verify(cookies).write(any(), any(), eq(tokens));
    }
}
