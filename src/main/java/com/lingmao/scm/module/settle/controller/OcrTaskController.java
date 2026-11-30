package com.lingmao.scm.module.settle.controller;

import com.lingmao.scm.common.page.PageQuery;
import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.settle.dto.OcrTaskRow;
import com.lingmao.scm.module.settle.service.StatementService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理后台 › AI 功能 的"最近的识别"（RFC 022 §4.6、§7）：识别记在对账单这边，所以接口放在这里。只给超级管理员 */
@Tag(name = "AI 功能")
@RestController
@RequestMapping("/api/admin/ocr/tasks")
@RequiredArgsConstructor
public class OcrTaskController {

    private final StatementService statementService;

    @Operation(summary = "最近的识别，新的在前：哪张对账单、几页、用量、成没成、人改了几格（只给超级管理员）")
    @GetMapping
    @PreAuthorize("@superAdmin.check(authentication)")
    public R<PageResult<OcrTaskRow>> page(@Valid PageQuery query) {
        return R.ok(statementService.ocrTasks(query));
    }
}
