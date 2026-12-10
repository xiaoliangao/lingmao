package com.lingmao.scm.module.system.controller;

import com.lingmao.scm.config.SecurityConfig;
import com.lingmao.scm.module.system.dto.DingTalkUserVO;
import com.lingmao.scm.module.system.dto.DingTalkUsersVO;
import com.lingmao.scm.module.system.dto.NotifyEvent;
import com.lingmao.scm.module.system.dto.NotifySettingsVO;
import com.lingmao.scm.module.system.service.AiSwitchService;
import com.lingmao.scm.module.system.service.DingTalkBindingService;
import com.lingmao.scm.module.system.service.DingTalkRobotService;
import com.lingmao.scm.module.system.dto.RobotSettingsReq;
import com.lingmao.scm.module.system.dto.RobotSettingsVO;
import com.lingmao.scm.module.system.service.NotifyService;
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
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

/** 消息推送只给超级管理员（RFC 019 §4）：带上真的安全配置测 */
@WebMvcTest(NotifyController.class)
@Import({SecurityConfig.class, SuperAdminCheck.class})
class NotifyControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private NotifyService notifyService;

    @MockitoBean
    private DingTalkBindingService bindingService;

    @MockitoBean
    private DingTalkRobotService robotService;

    @MockitoBean
    private PermissionService permissionService;

    @MockitoBean
    private AiSwitchService aiSwitchService;

    @MockitoBean
    private JwtUtil jwtUtil;

    @MockitoBean
    private LoginSessionStore loginSessionStore;

    /** 规则：超级管理员看得到配置状态和种类；改种类按枚举名收，不认识的名字 400 */
    @Test
    void superAdmin_seesAndSetsEvents() throws Exception {
        when(permissionService.loadRoleCodes(1L)).thenReturn(List.of("admin"));
        NotifySettingsVO vo = new NotifySettingsVO(false, false,
                List.of(new NotifySettingsVO.EventOption("DOC_REJECTED", "单据被驳回", "说明", true)), 2);
        when(notifyService.settings()).thenReturn(vo);
        when(notifyService.setEvents(List.of(NotifyEvent.DUE_WARNING))).thenReturn(vo);

        mockMvc.perform(get("/api/admin/notify").with(loginAs(1L)))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.configured").value(false))
                .andExpect(jsonPath("$.data.events[0].value").value("DOC_REJECTED"))
                .andExpect(jsonPath("$.data.failedCount").value(2));
        mockMvc.perform(put("/api/admin/notify/events").with(loginAs(1L))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"events\": [\"DUE_WARNING\"]}"))
                .andExpect(jsonPath("$.code").value(0));
        verify(notifyService).setEvents(List.of(NotifyEvent.DUE_WARNING));

        mockMvc.perform(put("/api/admin/notify/events").with(loginAs(1L))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"events\": [\"NO_SUCH\"]}"))
                .andExpect(jsonPath("$.code").value(400));
    }

    /** 规则：不是超级管理员 → 403，看不到也改不了 */
    @Test
    void notSuperAdmin_returns403() throws Exception {
        when(permissionService.loadRoleCodes(2L)).thenReturn(List.of("manager"));

        mockMvc.perform(get("/api/admin/notify").with(loginAs(2L))).andExpect(jsonPath("$.code").value(403));
        mockMvc.perform(put("/api/admin/notify/events").with(loginAs(2L))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"events\": []}"))
                .andExpect(jsonPath("$.code").value(403));
        verify(notifyService, never()).settings();
        verify(notifyService, never()).setEvents(any());
    }

    /**
     * 规则（RFC 022 §3.1）：钉钉对应列表的 id 回成字符串；手动选要带钉钉 userid，空的 400；不是超级管理员 403
     */
    @Test
    void dingTalkBinding() throws Exception {
        when(permissionService.loadRoleCodes(1L)).thenReturn(List.of("admin"));
        when(permissionService.loadRoleCodes(2L)).thenReturn(List.of("manager"));
        when(bindingService.users()).thenReturn(new DingTalkUsersVO(null, 12, null,
                List.of(new DingTalkUserVO(1234567890123456789L, "zhang", "张三", null, null, null, "MANY", 2))));

        mockMvc.perform(get("/api/admin/notify/dingtalk/users").with(loginAs(1L)))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.memberCount").value(12))
                .andExpect(jsonPath("$.data.rows[0].userId").value("1234567890123456789"))
                .andExpect(jsonPath("$.data.rows[0].state").value("MANY"));

        mockMvc.perform(put("/api/admin/notify/dingtalk/users/5").with(loginAs(1L))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"dingUserId\": \"u1\"}"))
                .andExpect(jsonPath("$.code").value(0));
        verify(bindingService).bind(5L, "u1");

        mockMvc.perform(put("/api/admin/notify/dingtalk/users/5").with(loginAs(1L))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"dingUserId\": \"\"}"))
                .andExpect(jsonPath("$.code").value(400));
        mockMvc.perform(put("/api/admin/notify/dingtalk/users/6").with(loginAs(2L))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"dingUserId\": \"u1\"}"))
                .andExpect(jsonPath("$.code").value(403));
        verify(bindingService, never()).bind(5L, "");
        verify(bindingService, never()).bind(6L, "u1");
    }

    /**
     * 规则（RFC 035 §3.6）：机器人设置只给超级管理员；卡片模板 ID 只收字母、数字、点、横线，别的 400
     */
    @Test
    void robotSettings() throws Exception {
        when(permissionService.loadRoleCodes(1L)).thenReturn(List.of("admin"));
        when(permissionService.loadRoleCodes(2L)).thenReturn(List.of("manager"));
        RobotSettingsVO vo = new RobotSettingsVO(true, "abc.schema", true, "CONNECTED", null, null, null, 3);
        when(robotService.settings()).thenReturn(vo);
        when(robotService.save(any())).thenReturn(vo);

        mockMvc.perform(get("/api/admin/notify/robot").with(loginAs(1L)))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.state").value("CONNECTED"))
                .andExpect(jsonPath("$.data.confirmedCount").value(3));
        mockMvc.perform(put("/api/admin/notify/robot").with(loginAs(1L))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\": true, \"cardTemplateId\": \"abc.schema\"}"))
                .andExpect(jsonPath("$.code").value(0));
        verify(robotService).save(new RobotSettingsReq(true, "abc.schema"));

        mockMvc.perform(put("/api/admin/notify/robot").with(loginAs(1L))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\": true, \"cardTemplateId\": \"<x>\"}"))
                .andExpect(jsonPath("$.code").value(400));
        mockMvc.perform(get("/api/admin/notify/robot").with(loginAs(2L))).andExpect(jsonPath("$.code").value(403));
        mockMvc.perform(put("/api/admin/notify/robot").with(loginAs(2L))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\": false}"))
                .andExpect(jsonPath("$.code").value(403));
        verify(robotService, never()).save(new RobotSettingsReq(false, null));
    }

    private static RequestPostProcessor loginAs(Long userId) {
        return authentication(new UsernamePasswordAuthenticationToken(new LoginUser(userId, "jti-" + userId), null, List.of()));
    }
}
