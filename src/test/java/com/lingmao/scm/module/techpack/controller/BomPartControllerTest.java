package com.lingmao.scm.module.techpack.controller;

import com.lingmao.scm.module.system.dto.DictOption;
import com.lingmao.scm.module.system.service.DictDataService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@WebMvcTest(BomPartController.class)
@AutoConfigureMockMvc(addFilters = false)
class BomPartControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean DictDataService dict;

    @Test void createReturnsStableValueAndLabel() throws Exception {
        when(dict.createOption("bom_part", "袋盖", null, "部位"))
                .thenReturn(new DictOption("袋盖", "CUSTOM_TEST", 1));
        mvc.perform(post("/api/bom-parts").contentType(MediaType.APPLICATION_JSON).content("{\"label\":\"袋盖\"}"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.value").value("CUSTOM_TEST"))
                .andExpect(jsonPath("$.data.label").value("袋盖"));
    }

    @Test void updateRequiresLabelAndSort() throws Exception {
        mvc.perform(put("/api/bom-parts/BODY").contentType(MediaType.APPLICATION_JSON).content("{\"label\":\"新名字\"}"))
                .andExpect(jsonPath("$.code").value(400));
        verify(dict, never()).updateOption(any(), any(), any(), anyInt(), any());
    }
}
