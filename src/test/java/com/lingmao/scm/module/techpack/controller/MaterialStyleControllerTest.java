package com.lingmao.scm.module.techpack.controller;

import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.config.SecurityConfig;
import com.lingmao.scm.module.system.service.AiSwitchService;
import com.lingmao.scm.module.system.service.PermissionService;
import com.lingmao.scm.module.techpack.dto.MaterialStyleQuery;
import com.lingmao.scm.module.techpack.dto.MaterialStyleVO;
import com.lingmao.scm.module.techpack.entity.PackStatus;
import com.lingmao.scm.module.techpack.service.TechPackService;
import com.lingmao.scm.security.JwtUtil;
import com.lingmao.scm.security.LoginSessionStore;
import com.lingmao.scm.security.LoginUser;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(MaterialStyleController.class)
@Import(SecurityConfig.class)
class MaterialStyleControllerTest {
    @Autowired private MockMvc mvc;
    @MockitoBean private TechPackService techPackService;
    @MockitoBean private JwtUtil jwtUtil;
    @MockitoBean private LoginSessionStore loginSessionStore;
    @MockitoBean private PermissionService permissionService;
    @MockitoBean private AiSwitchService aiSwitchService;

    @Test
    void styles_requiresBothMaterialAndStylePermission() throws Exception {
        for (String permission : List.of("basic:material:list", "style:style:list")) {
            mvc.perform(get("/api/materials/9/styles").with(loginAs(permission)))
                    .andExpect(jsonPath("$.code").value(403));
        }
        verify(techPackService, never()).materialStyles(anyLong(), any());
    }

    @Test
    void styles_bindsSearchAndPaginationAndReturnsVersions() throws Exception {
        MaterialStyleVO row = new MaterialStyleVO();
        row.setStyleId(42L); row.setPackId(7L); row.setPackVersion(2); row.setPackStatus(PackStatus.DRAFT); row.setUsedRows(3);
        when(techPackService.materialStyles(eq(9L), any())).thenReturn(new PageResult<>(List.of(row), 21));

        mvc.perform(get("/api/materials/9/styles").with(loginAs("basic:material:list", "style:style:list"))
                        .param("keyword", "风衣").param("page", "2").param("size", "10"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(21))
                .andExpect(jsonPath("$.data.list[0].styleId").value("42"))
                .andExpect(jsonPath("$.data.list[0].packStatus").value("DRAFT"))
                .andExpect(jsonPath("$.data.list[0].usedRows").value(3));
        ArgumentCaptor<MaterialStyleQuery> query = ArgumentCaptor.forClass(MaterialStyleQuery.class);
        verify(techPackService).materialStyles(eq(9L), query.capture());
        assertThat(query.getValue().getKeyword()).isEqualTo("风衣");
        assertThat(query.getValue().getPage()).isEqualTo(2);
        assertThat(query.getValue().getSize()).isEqualTo(10);
    }

    @Test
    void styles_rejectsAnonymousAndInvalidPageSize() throws Exception {
        mvc.perform(get("/api/materials/9/styles")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/materials/9/styles").with(loginAs("basic:material:list", "style:style:list"))
                        .param("size", "501"))
                .andExpect(jsonPath("$.code").value(400));
        verify(techPackService, never()).materialStyles(anyLong(), any());
    }

    private static RequestPostProcessor loginAs(String... permissions) {
        return authentication(new UsernamePasswordAuthenticationToken(new LoginUser(1L, "test"), null,
                Arrays.stream(permissions).map(SimpleGrantedAuthority::new).toList()));
    }
}
