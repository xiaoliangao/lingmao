package com.lingmao.scm.module.system.controller;

import com.lingmao.scm.common.log.OperLog;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.system.dto.AiModelReq;
import com.lingmao.scm.module.system.dto.AiModelVO;
import com.lingmao.scm.module.system.service.AiModelService;
import com.lingmao.scm.security.LoginUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理后台 › AI 功能 的模型服务（RFC 022 §7）：助手和对账单识别共用的地址、Key，两个模型名。只给超级管理员 */
@Tag(name = "AI 功能")
@RestController
@RequestMapping("/api/admin/ai-model")
@RequiredArgsConstructor
public class AiModelController {

    private final AiModelService aiModelService;

    @Operation(summary = "AI 功能用的模型服务现在的参数：Key 只回后 4 位（只给超级管理员）")
    @GetMapping
    @PreAuthorize("@superAdmin.check(authentication)")
    public R<AiModelVO> config() {
        return R.ok(aiModelService.config());
    }

    @Operation(summary = "保存模型服务的参数（只给超级管理员）：不调模型，存好后用 test 试；Key 空着是不改，两个模型名至少填一个")
    @PutMapping
    @PreAuthorize("@superAdmin.check(authentication)")
    @OperLog(module = "AI 功能", action = "改模型服务")
    public R<AiModelVO> save(@Valid @RequestBody AiModelReq req, @AuthenticationPrincipal LoginUser loginUser) {
        return R.ok(aiModelService.save(req, loginUser.userId()));
    }

    @Operation(summary = "清掉模型服务的参数（只给超级管理员）：助手、对账单识别都用不了")
    @DeleteMapping
    @PreAuthorize("@superAdmin.check(authentication)")
    @OperLog(module = "AI 功能", action = "清模型服务")
    public R<AiModelVO> clear() {
        return R.ok(aiModelService.clear());
    }

    @Operation(summary = "试一下（只给超级管理员）：助手的模型问一句话、识别的模型认一张带 4 位数的图，都通了回一句话，有不通的报 1000 说原因；会用掉一点额度")
    @PostMapping("/test")
    @PreAuthorize("@superAdmin.check(authentication)")
    public R<String> test() {
        return R.ok(aiModelService.test());
    }
}
