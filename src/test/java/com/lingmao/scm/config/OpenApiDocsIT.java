package com.lingmao.scm.config;

import com.jayway.jsonpath.JsonPath;
import com.lingmao.scm.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 真起应用导出一次接口文档（和发版导出 openapi.json 是同一份），看拆查询对象（default-flat-param-object）没把东西拆坏：
 * 上传、导入接口的 file 还在、是 multipart；当前登录的人没拆成参数；查询对象拆成了带说明的查询参数
 */
@IntegrationTest
class OpenApiDocsIT {
    @Autowired
    private WebApplicationContext context;

    @Test
    void rfc024EndpointsHaveSummariesAndNewDtoFieldsHaveDescriptions() throws Exception {
        String docs = MockMvcBuilders.webAppContextSetup(context).build()
                .perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        for (String[] endpoint : List.of(new String[]{"/api/colors/recent", "get"},
                new String[]{"/api/bom-parts", "get"}, new String[]{"/api/bom-parts", "post"},
                new String[]{"/api/bom-parts/{value}", "put"}, new String[]{"/api/bom-parts/{value}/enable", "post"},
                new String[]{"/api/bom-parts/{value}/disable", "post"})) {
            assertThat((String) JsonPath.read(docs, "$.paths['" + endpoint[0] + "']." + endpoint[1] + ".summary"))
                    .as(endpoint[0]).isNotBlank();
        }
        for (String[] dto : List.of(new String[]{"LoginReq", "rememberMe"}, new String[]{"RoleSaveReq", "allBusiness"},
                new String[]{"BomPartCreateReq", "label", "sort"}, new String[]{"BomPartUpdateReq", "label", "sort"},
                new String[]{"BomPartVO", "value", "label", "sort", "status", "builtin"},
                new String[]{"BomPartOption", "value", "label"})) {
            for (int i = 1; i < dto.length; i++) {
                assertThat((String) JsonPath.read(docs, "$.components.schemas." + dto[0] + ".properties." + dto[i] + ".description"))
                        .as(dto[0] + "." + dto[i]).isNotBlank();
            }
        }
    }

    @Test
    void apiDocs_flattenedWithoutLosingUploads() throws Exception {
        String docs = MockMvcBuilders.webAppContextSetup(context).build()
                .perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        for (String upload : List.of("/api/files", "/api/materials/import", "/api/orders/import", "/api/styles/import",
                "/api/suppliers/import", "/api/tech-packs/{id}/bom-import", "/api/inventory-counts/{id}/import",
                "/api/fg-docs/{id}/items/import", "/api/tech-packs/{id}/craft-import", "/api/craft-standard/from-excel")) {
            assertThat((String) JsonPath.read(docs, "$.paths['" + upload + "'].post.requestBody.content['multipart/form-data']"
                    + ".schema.properties.file.format")).as(upload).isEqualTo("binary");
        }
        // RFC 034：10 处导入都有 import-preview（multipart，file + options），import 另收页面上改好的 JSON 表
        for (String base : List.of("/api/suppliers", "/api/materials", "/api/categories", "/api/material-categories",
                "/api/size-groups", "/api/styles", "/api/users", "/api/orders", "/api/inventory-counts/{id}",
                "/api/fg-docs/{id}/items")) {
            String preview = "$.paths['" + base + "/import-preview'].post";
            assertThat((String) JsonPath.read(docs, preview + ".summary")).as(base).isNotBlank();
            assertThat((String) JsonPath.read(docs, preview + ".requestBody.content['multipart/form-data'].schema.properties.file.format"))
                    .as(base).isEqualTo("binary");
            List<String> options = JsonPath.read(docs, preview + ".parameters[?(@.name == 'options')].description");
            assertThat(options).as(base).singleElement().asString().contains("sourceSheet");
            assertThat((String) JsonPath.read(docs, "$.paths['" + base + "/import'].post.requestBody.content['application/json'].schema.$ref"))
                    .as(base).endsWith("/ImportTableForm");
            assertThat((String) JsonPath.read(docs, "$.paths['" + base + "/import'].post.requestBody.content['multipart/form-data']"
                    + ".schema.properties.file.format")).as(base).isEqualTo("binary");
        }
        List<String> orderImportParams = JsonPath.read(docs, "$.paths['/api/orders/import'].post.parameters[*].name");
        assertThat(orderImportParams).contains("companyId", "orderType").doesNotContain("file");
        List<String> userParams = JsonPath.read(docs, "$.paths..parameters[?(@.name == 'jti')].name");
        assertThat(userParams).isEmpty();
        List<String> pageDocs = JsonPath.read(docs, "$.paths['/api/warehouses'].get.parameters[?(@.name == 'page')].description");
        assertThat(pageDocs).containsExactly("第几页，从 1 开始，默认 1");
    }
}
