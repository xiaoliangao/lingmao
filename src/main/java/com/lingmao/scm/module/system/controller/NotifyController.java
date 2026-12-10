package com.lingmao.scm.module.system.controller;

import com.lingmao.scm.common.log.OperLog;
import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.system.dto.DingTalkBindReq;
import com.lingmao.scm.module.system.dto.DingTalkConfigReq;
import com.lingmao.scm.module.system.dto.DingTalkConfigVO;
import com.lingmao.scm.module.system.dto.DingTalkMemberVO;
import com.lingmao.scm.module.system.dto.DingTalkUsersVO;
import com.lingmao.scm.module.system.dto.NotifyEventsReq;
import com.lingmao.scm.module.system.dto.NotifyMessageQuery;
import com.lingmao.scm.module.system.dto.NotifyMessageRow;
import com.lingmao.scm.module.system.dto.NotifySettingsVO;
import com.lingmao.scm.module.system.dto.RobotSettingsReq;
import com.lingmao.scm.module.system.dto.RobotSettingsVO;
import com.lingmao.scm.module.system.service.DingTalkBindingService;
import com.lingmao.scm.module.system.service.DingTalkRobotService;
import com.lingmao.scm.module.system.service.NotifyService;
import com.lingmao.scm.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 管理后台 › 消息推送（甲方 11-27 答 Q65，RFC 019 §4）：只给超级管理员 */
@Tag(name = "消息推送")
@RestController
@RequestMapping("/api/admin/notify")
@RequiredArgsConstructor
public class NotifyController {

    private final NotifyService notifyService;
    private final DingTalkBindingService bindingService;
    private final DingTalkRobotService robotService;

    @Operation(summary = "钉钉配好没有、推哪几种消息、有几条发失败了（只给超级管理员）")
    @GetMapping
    @PreAuthorize("@superAdmin.check(authentication)")
    public R<NotifySettingsVO> settings() {
        return R.ok(notifyService.settings());
    }

    @Operation(summary = "改推哪几种消息（只给超级管理员）：立刻生效")
    @PutMapping("/events")
    @PreAuthorize("@superAdmin.check(authentication)")
    @OperLog(module = "消息推送", action = "改推送种类")
    public R<NotifySettingsVO> setEvents(@Valid @RequestBody NotifyEventsReq req) {
        return R.ok(notifyService.setEvents(req.events()));
    }

    @Operation(summary = "最近发的钉钉消息，新的在前；failed=true 只看发失败的（只给超级管理员）")
    @GetMapping("/messages")
    @PreAuthorize("@superAdmin.check(authentication)")
    public R<PageResult<NotifyMessageRow>> messages(@Valid NotifyMessageQuery query) {
        return R.ok(notifyService.messages(query));
    }

    @Operation(summary = "发失败的消息重发（只给超级管理员）：还在发、已经发出去的报 1000")
    @PostMapping("/messages/{id}/retry")
    @PreAuthorize("@superAdmin.check(authentication)")
    @OperLog(module = "消息推送", action = "重发")
    public R<Void> retry(@PathVariable("id") Long id) {
        notifyService.retry(id);
        return R.ok();
    }

    @Operation(summary = "钉钉应用现在用的参数：管理后台填的优先，没填用部署配置；Secret 只回后 4 位（只给超级管理员）")
    @GetMapping("/dingtalk")
    @PreAuthorize("@superAdmin.check(authentication)")
    public R<DingTalkConfigVO> dingTalk() {
        return R.ok(notifyService.dingTalkConfig());
    }

    @Operation(summary = "保存钉钉应用的参数（只给超级管理员）：先去钉钉取一次 token，不认的报 1000；立刻生效")
    @PutMapping("/dingtalk")
    @PreAuthorize("@superAdmin.check(authentication)")
    @OperLog(module = "消息推送", action = "改钉钉参数")
    public R<DingTalkConfigVO> saveDingTalk(@Valid @RequestBody DingTalkConfigReq req, @AuthenticationPrincipal LoginUser loginUser) {
        DingTalkConfigVO saved = notifyService.saveDingTalk(req, loginUser.userId());
        robotService.settingsChanged();
        return R.ok(saved);
    }

    @Operation(summary = "钉钉机器人：开关、AI 卡片模板、连接状态、本人确认绑定了几个人（只给超级管理员，RFC 035 §3.6）")
    @GetMapping("/robot")
    @PreAuthorize("@superAdmin.check(authentication)")
    public R<RobotSettingsVO> robot() {
        return R.ok(robotService.settings());
    }

    @Operation(summary = "改钉钉机器人的开关、AI 卡片模板（只给超级管理员）；连接半分钟内跟着变")
    @PutMapping("/robot")
    @PreAuthorize("@superAdmin.check(authentication)")
    @OperLog(module = "消息推送", action = "改钉钉机器人设置")
    public R<RobotSettingsVO> saveRobot(@Valid @RequestBody RobotSettingsReq req) {
        return R.ok(robotService.save(req));
    }

    @Operation(summary = "清掉管理后台填的钉钉参数，回到部署配置里的（只给超级管理员）")
    @DeleteMapping("/dingtalk")
    @PreAuthorize("@superAdmin.check(authentication)")
    @OperLog(module = "消息推送", action = "清钉钉参数")
    public R<DingTalkConfigVO> clearDingTalk() {
        DingTalkConfigVO cleared = notifyService.clearDingTalk();
        robotService.settingsChanged();
        return R.ok(cleared);
    }

    @Operation(summary = "给自己发一条测试消息（只给超级管理员）：当场发，不通的报钉钉的原话（1000）")
    @PostMapping("/test")
    @PreAuthorize("@superAdmin.check(authentication)")
    public R<String> test(@AuthenticationPrincipal LoginUser loginUser) {
        return R.ok(notifyService.test(loginUser.userId()));
    }

    @Operation(summary = "各账号对上了钉钉里的谁（只给超级管理员）：按名字对，没对上的在前；钉钉通讯录取不到时原因在 directoryError")
    @GetMapping("/dingtalk/users")
    @PreAuthorize("@superAdmin.check(authentication)")
    public R<DingTalkUsersVO> dingTalkUsers() {
        return R.ok(bindingService.users());
    }

    @Operation(summary = "还没对上的账号按名字和钉钉对一遍（只给超级管理员）：名字一样、两边都只有一个的对上；钉钉报错回 1000")
    @PostMapping("/dingtalk/users/match")
    @PreAuthorize("@superAdmin.check(authentication)")
    @OperLog(module = "消息推送", action = "按名字对应钉钉")
    public R<DingTalkUsersVO> matchDingTalkUsers() {
        return R.ok(bindingService.matchByName());
    }

    @Operation(summary = "钉钉应用通讯录范围里的人，手动选用（只给超级管理员）：名字、部门、已经对上了哪些账号")
    @GetMapping("/dingtalk/members")
    @PreAuthorize("@superAdmin.check(authentication)")
    public R<List<DingTalkMemberVO>> dingTalkMembers() {
        return R.ok(bindingService.members());
    }

    @Operation(summary = "手动给一个账号选钉钉里的人（只给超级管理员）")
    @PutMapping("/dingtalk/users/{userId}")
    @PreAuthorize("@superAdmin.check(authentication)")
    @OperLog(module = "消息推送", action = "手动对应钉钉")
    public R<Void> bindDingTalkUser(@PathVariable("userId") Long userId, @Valid @RequestBody DingTalkBindReq req) {
        bindingService.bind(userId, req.dingUserId());
        return R.ok();
    }

    @Operation(summary = "解除一个账号和钉钉的对应（只给超级管理员）：下次发消息时又按名字对")
    @DeleteMapping("/dingtalk/users/{userId}")
    @PreAuthorize("@superAdmin.check(authentication)")
    @OperLog(module = "消息推送", action = "解除钉钉对应")
    public R<Void> unbindDingTalkUser(@PathVariable("userId") Long userId) {
        bindingService.unbind(userId);
        return R.ok();
    }
}
