package com.lingmao.scm.module.system.controller;

import com.lingmao.scm.config.SecurityConfig;
import com.lingmao.scm.module.system.dto.OcrConfigReq;
import com.lingmao.scm.module.system.dto.OcrConfigVO;
import com.lingmao.scm.module.system.service.AiSwitchService;
import com.lingmao.scm.module.system.service.OcrSettingsService;
import com.lingmao.scm.module.system.service.PermissionService;
import com.lingmao.scm.security.JwtUtil;
import com.lingmao.scm.security.LoginSessionStore;
import com.lingmao.scm.security.LoginUser;
import com.lingmao.scm.security.SuperAdminCheck;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/** 识别服务只给超级管理员（RFC 022 §2）：Key 不回原文；地址不是 http(s) 的 400 */
@WebMvcTest(OcrSettingsController.class)
@Import({SecurityConfig.class, SuperAdminCheck.class})
class OcrSettingsControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private OcrSettingsService ocrSettingsService;

    @MockitoBean
    private PermissionService permissionService;

    @MockitoBean
    private AiSwitchService aiSwitchService;

    @MockitoBean
    private JwtUtil jwtUtil;

    @MockitoBean
    private LoginSessionStore loginSessionStore;

    /** 规则：超级管理员看得到（Key 只有后 4 位）、能存；地址乱写 400；别人 403 */
    @Test
    void superAdminOnly_andValidates() throws Exception {
        when(permissionService.loadRoleCodes(1L)).thenReturn(List.of("admin"));
        when(permissionService.loadRoleCodes(2L)).thenReturn(List.of("finance"));
        OcrConfigVO vo = new OcrConfigVO(true, "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-vl-max", "****abcd", false, null, null);
        when(ocrSettingsService.config()).thenReturn(vo);
        when(ocrSettingsService.save(any(), anyLong())).thenReturn(vo);

        mockMvc.perform(get("/api/admin/ocr").with(loginAs(1L)))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.keyHint").value("****abcd"))
                .andExpect(jsonPath("$.data.apiKey").doesNotExist());
        String ok = "{\"baseUrl\": \"https://dashscope.aliyuncs.com/compatible-mode/v1\", \"apiKey\": \"sk-new\", \"model\": \"qwen-vl-max\"}";
        mockMvc.perform(put("/api/admin/ocr").with(loginAs(1L)).contentType(MediaType.APPLICATION_JSON).content(ok))
                .andExpect(jsonPath("$.code").value(0));
        verify(ocrSettingsService).save(new OcrConfigReq("https://dashscope.aliyuncs.com/compatible-mode/v1", "sk-new", "qwen-vl-max"), 1L);

        mockMvc.perform(put("/api/admin/ocr").with(loginAs(1L)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"baseUrl\": \"dashscope.aliyuncs.com\", \"model\": \"m\"}"))
                .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(get("/api/admin/ocr").with(loginAs(2L))).andExpect(jsonPath("$.code").value(403));
        mockMvc.perform(put("/api/admin/ocr").with(loginAs(2L)).contentType(MediaType.APPLICATION_JSON).content(ok))
                .andExpect(jsonPath("$.code").value(403));
        verify(ocrSettingsService, never()).save(any(), org.mockito.ArgumentMatchers.eq(2L));
    }

    private static RequestPostProcessor loginAs(Long userId) {
        return authentication(new UsernamePasswordAuthenticationToken(new LoginUser(userId, "jti-" + userId), null, List.of()));
    }
}
