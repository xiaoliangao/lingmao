package com.lingmao.scm.module.contract.controller;

import com.lingmao.scm.config.SecurityConfig;
import com.lingmao.scm.module.contract.dto.ContractCreatedVO;
import com.lingmao.scm.module.contract.dto.ContractPreviewReq;
import com.lingmao.scm.module.contract.entity.ContractSource;
import com.lingmao.scm.module.contract.service.ContractService;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/** 合同接口（RFC 020 §7、§9）：生成要"生成、签回、作废"的权限；缺模板 400 */
@WebMvcTest(ContractController.class)
@Import(SecurityConfig.class)
class ContractControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @MockitoBean
    private ContractService contractService;
    @MockitoBean
    private AiSwitchService aiSwitchService;
    @MockitoBean
    private PermissionService permissionService;
    @MockitoBean
    private JwtUtil jwtUtil;
    @MockitoBean
    private LoginSessionStore loginSessionStore;

    /** 规则：只能看合同的不能生成（403）；有 edit 的走到 Service；不选模板 400 */
    @Test
    void create_needsEditPermissionAndTemplate() throws Exception {
        String body = "{\"sourceType\": \"PURCHASE_ORDER\", \"sourceId\": 7, \"templateId\": 3}";
        mockMvc.perform(post("/api/contracts").with(loginAs("contract:contract:list"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(403));
        verify(contractService, never()).create(any());

        when(contractService.create(any())).thenReturn(new ContractCreatedVO(9L, "HT202611300001"));
        mockMvc.perform(post("/api/contracts").with(loginAs("contract:contract:edit"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.no").value("HT202611300001"));
        ContractPreviewReq req = new ContractPreviewReq();
        req.setSourceType(ContractSource.PURCHASE_ORDER);
        req.setSourceId(7L);
        req.setTemplateId(3L);
        verify(contractService).create(req);

        mockMvc.perform(post("/api/contracts").with(loginAs("contract:contract:edit"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"sourceType\": \"PURCHASE_ORDER\", \"sourceId\": 7}"))
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.msg").value(org.hamcrest.Matchers.containsString("请选模板")));
    }

    private static RequestPostProcessor loginAs(String... permissions) {
        return authentication(new UsernamePasswordAuthenticationToken(new LoginUser(2L, "jti-2"), null,
                Arrays.stream(permissions).map(SimpleGrantedAuthority::new).toList()));
    }
}
