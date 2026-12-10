package com.lingmao.scm.module.system.controller;

import com.lingmao.scm.common.log.OperLog;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.system.dto.DingTalkBindCodeVO;
import com.lingmao.scm.module.system.dto.MyDingTalkVO;
import com.lingmao.scm.module.system.service.DingTalkSelfBindService;
import com.lingmao.scm.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 自己绑定钉钉（RFC 035 §3.2，头像菜单 › 绑定钉钉）：登录的人都能用，只管自己的账号；工厂账号调不到（没标 @FactoryAccess） */
@Tag(name = "认证")
@RestController
@RequestMapping("/api/auth/dingtalk")
@RequiredArgsConstructor
public class MyDingTalkController {

    private final DingTalkSelfBindService selfBindService;

    @Operation(summary = "我和钉钉的绑定：机器人开没开、绑没绑、怎么对上的")
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public R<MyDingTalkVO> mine(@AuthenticationPrincipal LoginUser loginUser) {
        return R.ok(selfBindService.mine(loginUser.userId()));
    }

    @Operation(summary = "换一个绑定用的 6 位数字（10 分钟有效），在钉钉里发给机器人；机器人没开 1000")
    @PostMapping("/code")
    @PreAuthorize("isAuthenticated()")
    public R<DingTalkBindCodeVO> code(@AuthenticationPrincipal LoginUser loginUser) {
        return R.ok(selfBindService.issueCode(loginUser.userId()));
    }

    @Operation(summary = "解绑：钉钉机器人不再认我（以后发通知时可能又按名字对上）")
    @DeleteMapping
    @PreAuthorize("isAuthenticated()")
    @OperLog(module = "钉钉", action = "解绑")
    public R<Void> unbind(@AuthenticationPrincipal LoginUser loginUser) {
        selfBindService.unbind(loginUser.userId());
        return R.ok();
    }
}
