package com.lingmao.scm.module.system.controller;

import com.lingmao.scm.common.log.OperLog;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.system.dto.OcrConfigReq;
import com.lingmao.scm.module.system.dto.OcrConfigVO;
import com.lingmao.scm.module.system.service.OcrSettingsService;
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

/** 管理后台 › 识别服务（RFC 022 §2）：看图模型的地址、Key、模型名。只给超级管理员 */
@Tag(name = "识别服务")
@RestController
@RequestMapping("/api/admin/ocr")
@RequiredArgsConstructor
public class OcrSettingsController {

    private final OcrSettingsService ocrSettingsService;

    @Operation(summary = "识别服务现在的参数：Key 只回后 4 位（只给超级管理员）")
    @GetMapping
    @PreAuthorize("@superAdmin.check(authentication)")
    public R<OcrConfigVO> config() {
        return R.ok(ocrSettingsService.config());
    }

    @Operation(summary = "保存识别服务的参数（只给超级管理员）：不调模型，存好后用 test 试；Key 空着是不改")
    @PutMapping
    @PreAuthorize("@superAdmin.check(authentication)")
    @OperLog(module = "识别服务", action = "改参数")
    public R<OcrConfigVO> save(@Valid @RequestBody OcrConfigReq req, @AuthenticationPrincipal LoginUser loginUser) {
        return R.ok(ocrSettingsService.save(req, loginUser.userId()));
    }

    @Operation(summary = "清掉识别服务的参数（只给超级管理员）：对账单上不能再传照片、PDF")
    @DeleteMapping
    @PreAuthorize("@superAdmin.check(authentication)")
    @OperLog(module = "识别服务", action = "清参数")
    public R<OcrConfigVO> clear() {
        return R.ok(ocrSettingsService.clear());
    }

    @Operation(summary = "试一下（只给超级管理员）：画一张带 4 位数的图让模型认，认对了回一句话，不对报 1000 说原因；会用掉一点额度")
    @PostMapping("/test")
    @PreAuthorize("@superAdmin.check(authentication)")
    public R<String> test() {
        return R.ok(ocrSettingsService.test());
    }
}
