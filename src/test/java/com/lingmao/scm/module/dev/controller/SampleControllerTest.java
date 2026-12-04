package com.lingmao.scm.module.dev.controller;

import com.lingmao.scm.config.SecurityConfig;
import com.lingmao.scm.module.dev.service.SampleService;
import com.lingmao.scm.module.style.dto.StyleCreateResult;
import com.lingmao.scm.module.system.service.AiSwitchService;
import com.lingmao.scm.module.system.service.PermissionService;
import com.lingmao.scm.security.JwtUtil;
import com.lingmao.scm.security.LoginSessionStore;
import com.lingmao.scm.security.LoginUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Arrays;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/** 样衣接口（RFC 021 §6）：转成款式单独一个权限，能改样衣的不一定能转 */
@WebMvcTest(SampleController.class)
@Import(SecurityConfig.class)
class SampleControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @MockitoBean
    private SampleService sampleService;
    @MockitoBean
    private AiSwitchService aiSwitchService;
    @MockitoBean
    private PermissionService permissionService;
    @MockitoBean
    private JwtUtil jwtUtil;
    @MockitoBean
    private LoginSessionStore loginSessionStore;

    /** 规则：只有 dev:sample:edit 的转款 403、不进 Service；有 dev:sample:convert 的走到 Service，返回新款号 */
    @Test
    void convert_needsConvertPermission() throws Exception {
        String body = "{\"codeMode\": \"AUTO\", \"name\": \"样衣转的款\", \"styleClass\": \"FS\", \"brand\": \"B1\", \"categoryId\": 3,"
                + " \"year\": 2027, \"season\": \"AUTUMN\", \"sizeGroupId\": 2, \"colors\": [{\"colorId\":5,\"image\":{\"url\":\"/files/a.jpg\",\"name\":\"a.jpg\"}}]}";
        mockMvc.perform(post("/api/samples/9/convert").with(loginAs("dev:sample:list", "dev:sample:edit"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(403));
        verify(sampleService, never()).convert(eq(9L), any());

        when(sampleService.convert(eq(9L), any())).thenReturn(new StyleCreateResult(50L, "FS2611300101", 4));
        mockMvc.perform(post("/api/samples/9/convert").with(loginAs("dev:sample:convert"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.code").value("FS2611300101"));
    }

    @Test
    void colorNamesRequiresListPermission() throws Exception {
        when(sampleService.colorNames(4L)).thenReturn(java.util.List.of("曜石黑"));
        mockMvc.perform(get("/api/samples/color-names").param("colorId", "4").with(loginAs("dev:sample:list")))
                .andExpect(jsonPath("$.data[0]").value("曜石黑"));
        mockMvc.perform(get("/api/samples/color-names").param("colorId", "4").with(loginAs()))
                .andExpect(jsonPath("$.code").value(403));
    }

    private static RequestPostProcessor loginAs(String... permissions) {
        return authentication(new UsernamePasswordAuthenticationToken(new LoginUser(2L, "jti-2"), null,
                Arrays.stream(permissions).map(SimpleGrantedAuthority::new).toList()));
    }
}
