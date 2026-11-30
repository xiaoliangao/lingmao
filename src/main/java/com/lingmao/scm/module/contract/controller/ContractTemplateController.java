package com.lingmao.scm.module.contract.controller;

import com.lingmao.scm.common.excel.ExcelPreview;
import com.lingmao.scm.common.log.OperLog;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.contract.dto.PlaceholderVO;
import com.lingmao.scm.module.contract.dto.TemplateQuery;
import com.lingmao.scm.module.contract.dto.TemplateRowVO;
import com.lingmao.scm.module.contract.dto.TemplateUploadVO;
import com.lingmao.scm.module.contract.dto.TemplateVersionVO;
import com.lingmao.scm.module.contract.entity.ContractKind;
import com.lingmao.scm.module.contract.service.ContractTemplateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/** 合同模板（RFC 020 §2，docs/api/11 §1） */
@Tag(name = "合同模板")
@RestController
@RequestMapping("/api/contract-templates")
@RequiredArgsConstructor
public class ContractTemplateController {

    private final ContractTemplateService templateService;

    @Operation(summary = "模板列表：每个模板带在用的那一版、一共出过几份合同")
    @GetMapping
    @PreAuthorize("hasAuthority('contract:contract:list')")
    public R<List<TemplateRowVO>> list(TemplateQuery query) {
        return R.ok(templateService.list(query));
    }

    @Operation(summary = "能写在模板里的占位符（PRD §6.11.1 那张表）")
    @GetMapping("/placeholders")
    @PreAuthorize("hasAuthority('contract:contract:list')")
    public R<List<PlaceholderVO>> placeholders() {
        return R.ok(templateService.placeholders());
    }

    @Operation(summary = "一个模板的所有版本，新的在前（旧版本停用了也能下载）")
    @GetMapping("/{id:\\d+}/versions")
    @PreAuthorize("hasAuthority('contract:contract:list')")
    public R<List<TemplateVersionVO>> versions(@PathVariable("id") long id) {
        return R.ok(templateService.versions(id));
    }

    @Operation(summary = "一个版本的模板文件读成表格数据，在页面里看")
    @GetMapping("/versions/{versionId:\\d+}/excel")
    @PreAuthorize("hasAuthority('contract:contract:list')")
    public R<ExcelPreview.Book> excel(@PathVariable("versionId") long versionId) {
        return R.ok(templateService.excel(versionId));
    }

    @Operation(summary = "导入模板（.xlsx）：出 V1；有系统不认识的占位符拒收，data 是不认识的那几个")
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('contract:template:edit')")
    @OperLog(module = "合同模板", action = "导入")
    public R<TemplateUploadVO> create(@RequestPart("file") MultipartFile file, @RequestParam("kind") ContractKind kind,
                                      @RequestParam("name") String name, @RequestParam(value = "remark", required = false) String remark) {
        return R.ok(templateService.create(file, kind, name, remark));
    }

    @Operation(summary = "更新模板：上传新文件出一个新版本，旧版本自动停用；已经生成的合同不受影响")
    @PostMapping(value = "/{id:\\d+}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('contract:template:edit')")
    @OperLog(module = "合同模板", action = "更新")
    public R<TemplateUploadVO> newVersion(@PathVariable("id") long id, @RequestPart("file") MultipartFile file,
                                          @RequestParam(value = "remark", required = false) String remark) {
        return R.ok(templateService.newVersion(id, file, remark));
    }

    @Operation(summary = "启用模板")
    @PostMapping("/{id:\\d+}/enable")
    @PreAuthorize("hasAuthority('contract:template:edit')")
    @OperLog(module = "合同模板", action = "启用")
    public R<Void> enable(@PathVariable("id") long id) {
        templateService.enable(id);
        return R.ok();
    }

    @Operation(summary = "停用模板：生成合同时选不到它，已经生成的合同不受影响")
    @PostMapping("/{id:\\d+}/disable")
    @PreAuthorize("hasAuthority('contract:template:edit')")
    @OperLog(module = "合同模板", action = "停用")
    public R<Void> disable(@PathVariable("id") long id) {
        templateService.disable(id);
        return R.ok();
    }

    @Operation(summary = "删除模板（连同所有版本）：出过合同的报 1005，只能停用")
    @DeleteMapping("/{id:\\d+}")
    @PreAuthorize("hasAuthority('contract:template:edit')")
    @OperLog(module = "合同模板", action = "删除")
    public R<Void> delete(@PathVariable("id") long id) {
        templateService.delete(id);
        return R.ok();
    }
}
