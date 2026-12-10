package com.lingmao.scm.module.techpack.controller;

import com.lingmao.scm.config.SecurityConfig;
import com.lingmao.scm.module.system.service.AiSwitchService;
import com.lingmao.scm.module.system.service.PermissionService;
import com.lingmao.scm.module.techpack.dto.CraftImportVO;
import com.lingmao.scm.module.techpack.dto.CraftStandardForm;
import com.lingmao.scm.module.techpack.service.CraftStandardService;
import com.lingmao.scm.module.techpack.service.TechPackCraftService;
import com.lingmao.scm.security.JwtUtil;
import com.lingmao.scm.security.LoginSessionStore;
import com.lingmao.scm.security.LoginUser;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 工艺单的接口（docs/api/01 §3.17）：认工艺单要编辑权限，导出、部位下拉能看就行；改公司标准要 techpack:craft:standard */
@WebMvcTest({TechPackCraftController.class, CraftStandardController.class})
@Import(SecurityConfig.class)
class TechPackCraftControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TechPackCraftService craftService;

    @MockitoBean
    private CraftStandardService standardService;

    /** SecurityConfig 要用，这里不走 token，给假的 */
    @MockitoBean
    private JwtUtil jwtUtil;

    @MockitoBean
    private LoginSessionStore loginSessionStore;

    @MockitoBean
    private PermissionService permissionService;

    @MockitoBean
    private AiSwitchService aiSwitchService;

    /** 规则（RFC 033 §6）：改公司标准没有 techpack:craft:standard 403、Service 不被调用；有的照常存；标题格式没写在入口 400 */
    @Test
    void saveStandard_needsStandardPermission() throws Exception {
        String body = "{\"texts\": [{\"section\": \"CUT\", \"content\": \"顺毛裁剪\"}], \"titleFormat\": \"{yy}{season}工艺单\"}";
        mockMvc.perform(put("/api/craft-standard").with(loginAs("techpack:pack:edit", "techpack:pack:list"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(403));
        verify(standardService, never()).save(any());

        mockMvc.perform(put("/api/craft-standard").with(loginAs("techpack:craft:standard"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(0));
        ArgumentCaptor<CraftStandardForm> captor = ArgumentCaptor.forClass(CraftStandardForm.class);
        verify(standardService).save(captor.capture());
        assertThat(captor.getValue().getTexts()).singleElement().satisfies(t -> assertThat(t.getContent()).isEqualTo("顺毛裁剪"));

        mockMvc.perform(put("/api/craft-standard").with(loginAs("techpack:craft:standard"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"texts\": []}"))
                .andExpect(jsonPath("$.code").value(400));
        MockMultipartFile file = new MockMultipartFile("file", "craft.xlsx", "application/octet-stream", new byte[]{1});
        mockMvc.perform(multipart("/api/craft-standard/from-excel").file(file).with(loginAs("techpack:pack:edit")))
                .andExpect(jsonPath("$.code").value(403));
    }

    /** 规则（docs/api/01 §3.17.2）：认工艺单要编辑权限，只能看的 403；文件名、第几张表原样给 Service */
    @Test
    void craftImport_needsEdit() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "TS101 工艺单.xlsx", "application/octet-stream", new byte[]{1});
        mockMvc.perform(multipart("/api/tech-packs/7/craft-import").file(file).with(loginAs("techpack:pack:list")))
                .andExpect(jsonPath("$.code").value(403));
        verify(craftService, never()).craftImport(anyLong(), any(), any(), any());

        CraftImportVO vo = new CraftImportVO();
        vo.setTable(1);
        when(craftService.craftImport(eq(7L), any(), eq("TS101 工艺单.xlsx"), eq(1))).thenReturn(vo);
        mockMvc.perform(multipart("/api/tech-packs/7/craft-import").file(file).param("table", "1").with(loginAs("techpack:pack:edit")))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.table").value(1));
    }

    /** 规则（docs/api/01 §3.17.3）：PDF 能看资料包就能导，文件名按 UTF-8 写进 Content-Disposition；withBom 原样给 Service */
    @Test
    void craftPdf_fileNameAndWithBom() throws Exception {
        mockMvc.perform(get("/api/tech-packs/7/craft-pdf").with(loginAs("style:style:list")))
                .andExpect(jsonPath("$.code").value(403));
        verify(craftService, never()).craftPdf(anyLong(), anyBoolean());

        when(craftService.craftPdf(7L, true)).thenReturn(new TechPackCraftService.Download("TS101-V2-工艺单-草稿.pdf", new byte[]{'%', 'P'}));
        mockMvc.perform(get("/api/tech-packs/7/craft-pdf").param("withBom", "true").with(loginAs("techpack:pack:list")))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.containsString("filename*=UTF-8''TS101-V2-%E5%B7%A5%E8%89%BA%E5%8D%95-%E8%8D%89%E7%A8%BF.pdf")));
    }

    private static RequestPostProcessor loginAs(String... permissions) {
        return authentication(new UsernamePasswordAuthenticationToken(new LoginUser(2L, "jti-2"), null,
                Arrays.stream(permissions).map(SimpleGrantedAuthority::new).toList()));
    }
}
