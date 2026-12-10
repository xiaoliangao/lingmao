package com.lingmao.scm.module.techpack.controller;

import com.lingmao.scm.config.SecurityConfig;
import org.mockito.ArgumentCaptor;
import com.lingmao.scm.module.techpack.dto.TechPackSaveReq;
import com.lingmao.scm.module.techpack.dto.CraftForm;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.system.dto.DictOption;
import com.lingmao.scm.module.system.service.AiSwitchService;
import com.lingmao.scm.module.system.service.PermissionService;
import com.lingmao.scm.module.techpack.dto.BomImportVO;
import com.lingmao.scm.module.techpack.dto.PublishProblem;
import com.lingmao.scm.module.techpack.dto.TechPackCostVO;
import com.lingmao.scm.module.techpack.service.TechPackCostService;
import com.lingmao.scm.module.techpack.service.TechPackService;
import com.lingmao.scm.security.JwtUtil;
import com.lingmao.scm.security.LoginSessionStore;
import com.lingmao.scm.security.LoginUser;
import org.junit.jupiter.api.Test;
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
import java.util.List;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@WebMvcTest(TechPackController.class)
@Import(SecurityConfig.class)
class TechPackControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TechPackService techPackService;

    @MockitoBean
    private com.lingmao.scm.module.system.service.DictDataService dictDataService;

    @MockitoBean
    private TechPackCostService costService;

    /** SecurityConfig 要用，这里不走 token，给假的 */
    @MockitoBean
    private JwtUtil jwtUtil;

    @MockitoBean
    private LoginSessionStore loginSessionStore;

    @MockitoBean
    private PermissionService permissionService;

    @MockitoBean
    private AiSwitchService aiSwitchService;

    /** 规则（docs/api/01 §3.10）：核价要 techpack:cost:query，只能看资料包的 403，Service 不被调用；有权限的照常返回 */
    @Test
    void cost_needsCostPermission() throws Exception {
        mockMvc.perform(get("/api/tech-packs/7/cost").with(loginAs("techpack:pack:list")))
                .andExpect(jsonPath("$.code").value(403));
        verify(costService, never()).cost(anyLong(), any());

        when(costService.cost(7L, null)).thenReturn(new TechPackCostVO());
        mockMvc.perform(get("/api/tech-packs/7/cost").with(loginAs("techpack:cost:query")))
                .andExpect(jsonPath("$.code").value(0));
    }

    /** 规则：生效要带 versionLock，没带在入口 400；只有编辑权限的点生效 403 */
    @Test
    void publish_validatesAndChecksPermission() throws Exception {
        mockMvc.perform(post("/api/tech-packs/7/publish").with(loginAs("techpack:pack:publish"))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(jsonPath("$.code").value(400));
        mockMvc.perform(post("/api/tech-packs/7/publish").with(loginAs("techpack:pack:edit"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"versionLock\": 3}"))
                .andExpect(jsonPath("$.code").value(403));
        verify(techPackService, never()).publish(anyLong(), anyInt());
    }

    /** 规则（RFC 026 §1）：生效前检查能看资料包的人就能查，原样返回问题清单；没有查看权限 403 */
    @Test
    void publishCheck_needsListPermission() throws Exception {
        mockMvc.perform(get("/api/tech-packs/7/publish-check").with(loginAs("style:style:list")))
                .andExpect(jsonPath("$.code").value(403));
        verify(techPackService, never()).publishCheck(anyLong());

        when(techPackService.publishCheck(7L)).thenReturn(List.of(new PublishProblem(3, "黑色还没配料")));
        mockMvc.perform(get("/api/tech-packs/7/publish-check").with(loginAs("techpack:pack:list")))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].row").value(3))
                .andExpect(jsonPath("$.data[0].message").value("黑色还没配料"));
    }

    /**
     * 规则（RFC 011 §4）：从 BOM 表导入要编辑权限，只能看的 403；picks 是"行号:物料 id"，逗号分开，原样转成 map 给 Service，
     * 格式不对在入口 400
     */
    @Test
    void bomImport_needsEditAndParsesPicks() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "bom.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", new byte[]{1});
        mockMvc.perform(multipart("/api/tech-packs/7/bom-import").file(file).with(loginAs("techpack:pack:list")))
                .andExpect(jsonPath("$.code").value(403));
        verify(techPackService, never()).bomImport(anyLong(), any(), any(), anyMap());

        when(techPackService.bomImport(eq(7L), any(), eq(1), eq(Map.of(7, 12L, 9, 15L))))
                .thenReturn(new BomImportVO(List.of(), 1, List.of(), null, null, List.of()));
        mockMvc.perform(multipart("/api/tech-packs/7/bom-import").file(file).param("sheet", "1").param("picks", "7:12, 9:15")
                        .with(loginAs("techpack:pack:edit")))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.sheet").value(1));

        mockMvc.perform(multipart("/api/tech-packs/7/bom-import").file(file).param("picks", "7-12")
                        .with(loginAs("techpack:pack:edit")))
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void bomPartsAcceptsEitherBomOwner() throws Exception {
        when(dictDataService.findOrCreateOption("bom_part", "袋盖")).thenReturn(new DictOption("袋盖", "POCKET", 1));
        for (String permission : List.of("techpack:bom:dev", "techpack:bom:prod")) {
            mockMvc.perform(post("/api/tech-packs/bom-parts").with(loginAs(permission)).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"label\":\"袋盖\"}")).andExpect(jsonPath("$.data.value").value("POCKET"))
                    .andExpect(jsonPath("$.data.label").value("袋盖"));
        }
    }

    @Test
    void recognizeAndImportCheckedBom() throws Exception {
        mockMvc.perform(post("/api/tech-packs/7/bom-recognize").with(loginAs("techpack:pack:edit")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"files\":[{\"url\":\"/files/b.png\",\"name\":\"b.png\"}]}")).andExpect(jsonPath("$.code").value(0));
        verify(techPackService).recognizeBom(eq(7L), any());
        String table = "{\"taskId\":\"1\",\"rows\":[[\"棉布\"]],\"picks\":{\"1\":\"3\"}}";
        mockMvc.perform(post("/api/tech-packs/7/bom-import-table").with(loginAs("techpack:pack:list")).contentType(MediaType.APPLICATION_JSON)
                        .content(table)).andExpect(jsonPath("$.code").value(403));
        mockMvc.perform(post("/api/tech-packs/7/bom-import-table").with(loginAs("techpack:pack:edit")).contentType(MediaType.APPLICATION_JSON)
                        .content(table)).andExpect(jsonPath("$.code").value(0));
        verify(techPackService).importTable(7L, new com.lingmao.scm.module.techpack.dto.BomImportTableReq(1L, List.of(List.of("棉布")), Map.of(1, 3L)));
    }

    /**
     * 规则（docs/api/01 §3.17.1）：保存带工艺单，格子里的数和"/"原样交给 Service；尺码组没有的码 Service 报 1000，原样返回。
     * 工艺说明没写段名在入口 400，Service 不被调用
     */
    @Test
    void save_craftOutOfGroupSize_1000() throws Exception {
        when(techPackService.save(eq(7L), any())).thenThrow(new BizException("尺寸表里有尺码组没有的码：7XL"));
        String body = """
                {"versionLock": 2, "craft": {"sizeChart": [{"part": "衣长", "tolPlus": 1, "values": {"S": 66.5, "M": "/", "7XL": 80},
                 "splits": ["M"]}], "texts": [{"section": "SEW", "content": "针距 3cm 12 针"}], "packingMode": "FLAT"}}""";
        mockMvc.perform(put("/api/tech-packs/7").with(loginAs("techpack:pack:edit")).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(1000))
                .andExpect(jsonPath("$.msg").value("尺寸表里有尺码组没有的码：7XL"));
        ArgumentCaptor<TechPackSaveReq> captor = ArgumentCaptor.forClass(TechPackSaveReq.class);
        verify(techPackService).save(eq(7L), captor.capture());
        CraftForm craft = captor.getValue().getCraft();
        assertThat(craft.getSizeChart().getFirst().getValues()).containsKeys("S", "M", "7XL").containsEntry("M", "/");
        assertThat(craft.getSizeChart().getFirst().getSplits()).containsExactly("M");
        assertThat(craft.getTexts().getFirst().getSection()).isEqualTo("SEW");
        assertThat(craft.getPackingMode()).isEqualTo("FLAT");

        mockMvc.perform(put("/api/tech-packs/7").with(loginAs("techpack:pack:edit")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"versionLock\": 2, \"craft\": {\"texts\": [{\"section\": \"\", \"content\": \"x\"}]}}"))
                .andExpect(jsonPath("$.code").value(400));
        verify(techPackService).save(anyLong(), any());
    }

    private static RequestPostProcessor loginAs(String... permissions) {
        return authentication(new UsernamePasswordAuthenticationToken(new LoginUser(2L, "jti-2"), null,
                Arrays.stream(permissions).map(SimpleGrantedAuthority::new).toList()));
    }
}
