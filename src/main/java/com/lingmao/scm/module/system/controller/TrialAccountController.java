package com.lingmao.scm.module.system.controller;

import com.lingmao.scm.common.log.OperLog;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.system.dto.AuthTokens;
import com.lingmao.scm.module.system.dto.TrialAccountVO;
import com.lingmao.scm.module.system.service.AuthService;
import com.lingmao.scm.module.system.service.TrialAccountService;
import com.lingmao.scm.security.FactoryAccess;
import com.lingmao.scm.security.LoginUser;
import com.lingmao.scm.security.SessionCookies;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 试用环境的「切换账号」（见 TrialAccountService）：部署配置没填 SCM_TRIAL_SWITCH_PREFIX 时两个接口都是 403 */
@Tag(name = "认证")
@RestController
@RequestMapping("/api/auth/trial-accounts")
@RequiredArgsConstructor
public class TrialAccountController {

    private final TrialAccountService trialAccounts;
    private final AuthService authService;
    private final SessionCookies cookies;

    @Operation(summary = "能切换到的测试账号（试用环境才开；没开、或者我不是超级管理员也不是测试账号回 403）")
    @GetMapping
    @FactoryAccess
    public R<List<TrialAccountVO>> list(@AuthenticationPrincipal LoginUser loginUser) {
        return R.ok(trialAccounts.list(loginUser));
    }

    @Operation(summary = "切换到这个测试账号：不用密码，当前登录作废，和登录一样写 Cookie、返回新的 token")
    @PostMapping("/{id}/switch")
    @FactoryAccess
    @OperLog(module = "认证", action = "切换账号")
    public R<String> switchTo(@AuthenticationPrincipal LoginUser loginUser, @PathVariable Long id,
                              HttpServletRequest request, HttpServletResponse response) {
        cookies.requireRefreshHeader(request);
        AuthTokens tokens = trialAccounts.switchTo(loginUser, id);
        authService.revokeRefresh(cookies.read(request, SessionCookies.REFRESH), cookies.read(request, SessionCookies.BROWSER));
        cookies.write(request, response, tokens);
        return R.ok(tokens.accessToken());
    }
}
