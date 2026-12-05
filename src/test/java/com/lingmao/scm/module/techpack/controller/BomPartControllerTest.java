package com.lingmao.scm.module.techpack.controller;

import com.lingmao.scm.module.system.dto.DictOption;
import com.lingmao.scm.module.system.entity.DictData;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.module.system.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@WebMvcTest(BomPartController.class)
@AutoConfigureMockMvc(addFilters = false)
class BomPartControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean DictDataService dict;
    @MockitoBean UserService users;

    @Test void listReturnsCreatorNamesTimesAndNullForSystemInOneBatch() throws Exception {
        OffsetDateTime time = OffsetDateTime.parse("2026-12-05T20:00:00+08:00");
        when(dict.listOptions("bom_part")).thenReturn(List.of(
                part("CUSTOM_A", 7L, false, time), part("CUSTOM_B", 7L, false, time),
                part("CUSTOM_C", 9L, false, time), part("SYSTEM", null, false, time),
                part("BUILTIN", 7L, true, time)));
        when(users.nicknames(List.of(7L, 9L))).thenReturn(Map.of(7L, "小林", 9L, "小陈"));

        mvc.perform(get("/api/bom-parts"))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].createByName").value("小林"))
                .andExpect(jsonPath("$.data[1].createByName").value("小林"))
                .andExpect(jsonPath("$.data[2].createByName").value("小陈"))
                .andExpect(jsonPath("$.data[3].createByName").hasJsonPath())
                .andExpect(jsonPath("$.data[3].createByName").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data[4].createByName").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data[0].createTime").value("2026-12-05T20:00:00+08:00"));
        verify(users).nicknames(List.of(7L, 9L));
        verifyNoMoreInteractions(users);
    }

    private static DictData part(String value, Long creator, boolean builtin, OffsetDateTime time) {
        DictData part = new DictData();
        part.setValue(value);
        part.setLabel(value);
        part.setSort(1);
        part.setStatus(1);
        part.setBuiltin(builtin);
        part.setCreateBy(creator);
        part.setCreateTime(time);
        return part;
    }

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
