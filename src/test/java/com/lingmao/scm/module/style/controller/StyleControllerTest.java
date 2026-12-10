package com.lingmao.scm.module.style.controller;

import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.config.SecurityConfig;
import com.lingmao.scm.module.style.dto.SkuSelection;
import com.lingmao.scm.module.style.dto.StyleCreateResult;
import com.lingmao.scm.module.style.service.StyleService;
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

import java.time.Clock;
import java.util.Arrays;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/** 带上真的安全配置，测"谁能调"（RFC 005 §12）：没有新增权限调预览 403；名称为空 400；选款式登录即可 */
@WebMvcTest(StyleController.class)
@Import(SecurityConfig.class)
class StyleControllerTest {

    private static final String BODY = """
            {"codeMode": "AUTO", "name": "%s", "styleClass": "FS", "brand": "TB", "categoryId": 3, "year": 2027,
             "season": "SPRING", "sizeGroupId": 7, "designerId": 21, "colors": [{"colorId":11,"image":{"url":"/files/a.jpg","name":"a.jpg"}},{"colorId":12,"image":{"url":"/files/b.jpg","name":"b.jpg"}}]}
            """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private StyleService styleService;

    /** 导出文件名带日期要用 */
    @MockitoBean
    private Clock clock;

    /** SecurityConfig 要用，这里不走 token，给假的 */
    @MockitoBean
    private JwtUtil jwtUtil;

    @MockitoBean
    private LoginSessionStore loginSessionStore;

    @MockitoBean
    private PermissionService permissionService;

    @MockitoBean
    private AiSwitchService aiSwitchService;

    /** 规则：款号预览要新增权限：只有查看权限的 403，Service 不被调用 */
    @Test
    void codePreview_withoutAddPermission_returns403() throws Exception {
        mockMvc.perform(get("/api/styles/code-preview").param("styleClass", "FS").param("designerId", "21")
                        .with(loginAs("style:style:list")))
                .andExpect(jsonPath("$.code").value(403));

        verify(styleService, never()).codePreview(anyString(), anyLong(), any(), any(), any());
    }

    /** 规则：有新增权限能预览 */
    @Test
    void codePreview_withAddPermission_ok() throws Exception {
        when(styleService.codePreview("FS", 21L, null, null, null)).thenReturn("FS2611080701");

        mockMvc.perform(get("/api/styles/code-preview").param("styleClass", "FS").param("designerId", "21")
                        .with(loginAs("style:style:add")))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").value("FS2611080701"));
    }

    /** 规则：有新增权限，名称为空在入口返回 400 */
    @Test
    void create_blankName_returns400() throws Exception {
        mockMvc.perform(post("/api/styles").with(loginAs("style:style:add"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.formatted(" ")))
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.msg").value("款式名称不能为空"));

        verify(styleService, never()).create(any());
    }

    /** 规则：合法的请求交给 Service，返回实际的款号 */
    @Test
    void create_ok_returnsCode() throws Exception {
        when(styleService.create(any())).thenReturn(new StyleCreateResult(100L, "FS2611080701", 10));

        mockMvc.perform(post("/api/styles").with(loginAs("style:style:add"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.formatted("测试风衣")))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.code").value("FS2611080701"))
                .andExpect(jsonPath("$.data.skuCount").value(10));
    }

    /** 规则：选款式的弹窗给价格档案、订单用，登录即可；没登录 401 */
    @Test
    void pick_loginOnly() throws Exception {
        when(styleService.pick(any())).thenReturn(new PageResult<>(List.of(), 0));

        mockMvc.perform(get("/api/styles/pick").with(loginAs()))
                .andExpect(jsonPath("$.code").value(0));
        mockMvc.perform(get("/api/styles/pick"))
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void colorImageOptionalForAddingButReplacementStillRequiresFile() throws Exception {
        mockMvc.perform(post("/api/styles/7/colors").with(loginAs("style:style:edit")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"colors\":[{\"colorId\":\"2\"}]}")).andExpect(jsonPath("$.code").value(0));
        verify(styleService).addColors(7L, List.of(new com.lingmao.scm.module.style.dto.StyleColorInput(2L, null)));
        mockMvc.perform(put("/api/styles/7/colors/2/image").with(loginAs("style:style:edit")).contentType(MediaType.APPLICATION_JSON)
                        .content("{}")).andExpect(jsonPath("$.code").value(400));
        when(styleService.replaceColorImage(eq(7L), eq(2L), any())).thenReturn(
                new com.lingmao.scm.module.biz.dto.AttachmentVO(1L, "/files/a.png", null, "a.png", 2L));
        mockMvc.perform(put("/api/styles/7/colors/2/image").with(loginAs("style:style:edit")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"file\":{\"name\":\"a.png\",\"url\":\"/files/a.png\"}}"))
                .andExpect(jsonPath("$.data.url").value("/files/a.png"));
    }

    @Test
    void create_acceptsColorWithoutImage() throws Exception {
        when(styleService.create(any())).thenReturn(new StyleCreateResult(100L, "FS2611080701", 5));
        String body = BODY.formatted("测试风衣").replace("\"image\":{\"url\":\"/files/a.jpg\",\"name\":\"a.jpg\"},", "")
                .replace(",\"image\":{\"url\":\"/files/a.jpg\",\"name\":\"a.jpg\"}", "");
        mockMvc.perform(post("/api/styles").with(loginAs("style:style:add")).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void generateAndPriceSelectedSkus() throws Exception {
        when(styleService.generateSkus(7L, new SkuSelection(List.of(2L), List.of("M")))).thenReturn(1);
        mockMvc.perform(post("/api/styles/7/skus/generate").with(loginAs("style:style:edit")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"colorIds\":[\"2\"],\"sizeCodes\":[\"M\"]}")).andExpect(jsonPath("$.data").value(1));
        when(styleService.updatePrices(eq(7L), any())).thenReturn(2);
        mockMvc.perform(put("/api/styles/7/skus/prices").with(loginAs("style:style:edit")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"skuIds\":[\"1\",\"2\"],\"prices\":{\"tagPrice\":null,\"listPrice\":123}}"))
                .andExpect(jsonPath("$.data").value(2));
    }

    @Test
    void skuPricesExport() throws Exception {
        when(clock.instant()).thenReturn(java.time.Instant.EPOCH);
        when(clock.getZone()).thenReturn(java.time.ZoneOffset.UTC);
        byte[] book = {1, 2};
        when(styleService.exportPrices(any())).thenReturn(book);
        mockMvc.perform(get("/api/styles/sku-prices/export").param("keyword", "FS").with(loginAs("style:style:export")))
                .andExpect(content().bytes(book));
    }

    /** 规则（RFC 033 §3.1）：一步换尺码组要改款式、删款式两个权限，只有改的 403；没给尺码组 400；返回新生成的 SKU 个数 */
    @Test
    void switchSizeGroup_needsEditAndRemove() throws Exception {
        mockMvc.perform(post("/api/styles/5/switch-size-group").with(loginAs("style:style:edit"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"sizeGroupId\": 9}"))
                .andExpect(jsonPath("$.code").value(403));
        verify(styleService, never()).switchSizeGroup(anyLong(), anyLong());
        mockMvc.perform(post("/api/styles/5/switch-size-group").with(loginAs("style:style:edit", "style:style:remove"))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(jsonPath("$.code").value(400));

        when(styleService.switchSizeGroup(5L, 9L)).thenReturn(6);
        mockMvc.perform(post("/api/styles/5/switch-size-group").with(loginAs("style:style:edit", "style:style:remove"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"sizeGroupId\": 9}"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").value(6));
    }

    private static RequestPostProcessor loginAs(String... permissions) {
        return authentication(new UsernamePasswordAuthenticationToken(new LoginUser(2L, "jti-2"), null,
                Arrays.stream(permissions).map(SimpleGrantedAuthority::new).toList()));
    }
}
