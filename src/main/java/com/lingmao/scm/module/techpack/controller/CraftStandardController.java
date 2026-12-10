package com.lingmao.scm.module.techpack.controller;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.log.OperLog;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.techpack.dto.CraftStandardForm;
import com.lingmao.scm.module.techpack.dto.CraftStandardFromExcelVO;
import com.lingmao.scm.module.techpack.dto.CraftStandardVO;
import com.lingmao.scm.module.techpack.service.CraftStandardService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

/** 工艺单的公司标准（RFC 033 §6，docs/api/01 §3.17.5）：看谁都能看（有资料包的查看），改要 techpack:craft:standard */
@Tag(name = "资料包")
@RestController
@RequestMapping("/api/craft-standard")
@RequiredArgsConstructor
public class CraftStandardController {

    private final CraftStandardService standardService;

    @Operation(summary = "工艺单的公司标准：各段标准文字、标题格式、logo 和两份参考文件、最后改的人和时间")
    @GetMapping
    @PreAuthorize("hasAuthority('techpack:pack:list')")
    public R<CraftStandardVO> get() {
        return R.ok(standardService.get());
    }

    @Operation(summary = "改工艺单的公司标准（整份保存）")
    @PutMapping
    @PreAuthorize("hasAuthority('techpack:craft:standard')")
    @OperLog(module = "工艺单公司标准", action = "保存")
    public R<Void> save(@Valid @RequestBody CraftStandardForm form) {
        standardService.save(form);
        return R.ok();
    }

    @Operation(summary = "从一份工艺单 Excel 取各段文字（不认尺寸表、不写库）")
    @PostMapping(value = "/from-excel", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('techpack:craft:standard')")
    public R<CraftStandardFromExcelVO> fromExcel(@RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BizException("文件不能为空");
        }
        try (InputStream in = file.getInputStream()) {
            return R.ok(standardService.fromExcel(in));
        } catch (IOException e) {
            throw new UncheckedIOException("读取上传的文件失败", e);
        }
    }
}
