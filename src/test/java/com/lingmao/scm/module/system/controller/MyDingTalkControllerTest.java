package com.lingmao.scm.module.system.controller;

import com.lingmao.scm.config.SecurityConfig;
import com.lingmao.scm.module.system.dto.DingTalkBindCodeVO;
import com.lingmao.scm.module.system.dto.MyDingTalkVO;
import com.lingmao.scm.module.system.service.AiSwitchService;
import com.lingmao.scm.module.system.service.DingTalkSelfBindService;
import com.lingmao.scm.module.system.service.PermissionService;
import com.lingmao.scm.security.JwtUtil;
import com.lingmao.scm.security.LoginSessionStore;
import com.lingmao.scm.security.LoginUser;
import com.lingmao.scm.security.SuperAdminCheck;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.OffsetDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/** 自己绑定钉钉（RFC 035 §3.2）：只管登录的人自己的账号，没登录 401 */
@WebMvcTest(MyDingTalkController.class)
@Import({SecurityConfig.class, SuperAdminCheck.class})
class MyDingTalkControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DingTalkSelfBindService selfBindService;

    @MockitoBean
    private PermissionService permissionService;

    @MockitoBean
    private AiSwitchService aiSwitchService;

    @MockitoBean
    private JwtUtil jwtUtil;

    @MockitoBean
    private LoginSessionStore loginSessionStore;

    /** 规则：看、拿数字、解绑都按登录的人自己（不收别人的 id）；没登录 401 */
    @Test
    void ownAccountOnly() throws Exception {
        when(selfBindService.mine(7L)).thenReturn(new MyDingTalkVO(true, "CONFIRMED", "张三"));
        when(selfBindService.issueCode(7L)).thenReturn(new DingTalkBindCodeVO("012345", OffsetDateTime.parse("2026-12-10T10:10:00+08:00")));

        mockMvc.perform(get("/api/auth/dingtalk").with(loginAs(7L)))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.bind").value("CONFIRMED"))
                .andExpect(jsonPath("$.data.dingName").value("张三"));
        mockMvc.perform(post("/api/auth/dingtalk/code").with(loginAs(7L)))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.code").value("012345"));
        mockMvc.perform(delete("/api/auth/dingtalk").with(loginAs(7L)))
                .andExpect(jsonPath("$.code").value(0));
        verify(selfBindService).unbind(7L);

        mockMvc.perform(post("/api/auth/dingtalk/code")).andExpect(jsonPath("$.code").value(401));
        verify(selfBindService, times(1)).issueCode(anyLong());
    }

    private static RequestPostProcessor loginAs(Long userId) {
        return authentication(new UsernamePasswordAuthenticationToken(new LoginUser(userId, "jti-" + userId), null, List.of()));
    }
}
