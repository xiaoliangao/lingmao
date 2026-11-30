package com.lingmao.scm.module.system.controller;

import com.lingmao.scm.common.llm.VisionSettings;
import com.lingmao.scm.config.SecurityConfig;
import com.lingmao.scm.module.system.dto.AiModelVO;
import com.lingmao.scm.module.system.service.AiModelService;
import com.lingmao.scm.module.system.service.AiSwitchService;
import com.lingmao.scm.module.system.service.PermissionService;
import com.lingmao.scm.security.JwtUtil;
import com.lingmao.scm.security.LoginSessionStore;
import com.lingmao.scm.security.SuperAdminCheck;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 助手服务取模型参数（RFC 022 §7）：不用登录，靠 X-Internal-Key；带上真的安全配置测 */
@WebMvcTest(controllers = AssistantInternalController.class, properties = "scm.assistant.internal-key=test-internal-key")
@Import({SecurityConfig.class, SuperAdminCheck.class})
class AssistantInternalControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AiModelService aiModelService;

    @MockitoBean
    private PermissionService permissionService;

    @MockitoBean
    private AiSwitchService aiSwitchService;

    @MockitoBean
    private JwtUtil jwtUtil;

    @MockitoBean
    private LoginSessionStore loginSessionStore;

    /** 规则：Key 对了才给（不用登录）；没带、带错 403；管理后台没配助手的模型时 data 是 null（助手用 .env 里的） */
    @Test
    void needsInternalKey() throws Exception {
        when(aiModelService.assistant()).thenReturn(Optional.of(new VisionSettings("https://llm.example/v1", "sk-real", "qwen-plus")));
        when(aiModelService.config()).thenReturn(new AiModelVO(true, false, "https://llm.example/v1", "qwen-plus", null, "external",
                "****real", false, null, null));

        mockMvc.perform(get("/internal/assistant/llm")).andExpect(status().isForbidden());
        mockMvc.perform(get("/internal/assistant/llm").header("X-Internal-Key", "wrong")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.data").doesNotExist());
        mockMvc.perform(get("/internal/assistant/llm").header("X-Internal-Key", "test-internal-key"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.apiKey").value("sk-real"))
                .andExpect(jsonPath("$.data.model").value("qwen-plus"))
                .andExpect(jsonPath("$.data.mode").value("external"));

        when(aiModelService.assistant()).thenReturn(Optional.empty());
        mockMvc.perform(get("/internal/assistant/llm").header("X-Internal-Key", "test-internal-key"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    /** 规则：部署配置里没有这个 Key（开发环境、没升级 .env 的）：整个接口当不存在 */
    @Test
    void noKeyConfigured_404() {
        AssistantInternalController c = new AssistantInternalController(mock(AiModelService.class), " ");
        assertThat(c.llm("").getStatusCode().value()).isEqualTo(404);
        assertThat(c.llm(null).getStatusCode().value()).isEqualTo(404);
    }
}
