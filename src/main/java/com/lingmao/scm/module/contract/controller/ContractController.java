package com.lingmao.scm.module.contract.controller;

import com.lingmao.scm.common.excel.ExcelPreview;
import com.lingmao.scm.common.log.OperLog;
import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.contract.dto.ContractCreatedVO;
import com.lingmao.scm.module.contract.dto.ContractDetailVO;
import com.lingmao.scm.module.contract.dto.ContractPreviewReq;
import com.lingmao.scm.module.contract.dto.ContractPreviewVO;
import com.lingmao.scm.module.contract.dto.ContractQuery;
import com.lingmao.scm.module.contract.dto.ContractRowVO;
import com.lingmao.scm.module.contract.dto.ContractSignReq;
import com.lingmao.scm.module.contract.entity.ContractSource;
import com.lingmao.scm.module.contract.service.ContractService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 合同（RFC 020，PRD §6.11.2，docs/api/11 §2） */
@Tag(name = "合同")
@RestController
@RequestMapping("/api/contracts")
@RequiredArgsConstructor
public class ContractController {

    private final ContractService contractService;

    @Operation(summary = "合同列表，新的在前；没有对应价格权限的金额是 null")
    @GetMapping
    @PreAuthorize("hasAuthority('contract:contract:list')")
    public R<PageResult<ContractRowVO>> page(@Valid ContractQuery query) {
        return R.ok(contractService.page(query));
    }

    @Operation(summary = "一张采购单 / 生产单的合同（作废的也列），新的在前")
    @GetMapping("/of-source")
    @PreAuthorize("hasAuthority('contract:contract:list')")
    public R<List<ContractRowVO>> ofSource(@RequestParam("sourceType") ContractSource sourceType, @RequestParam("sourceId") long sourceId) {
        return R.ok(contractService.ofSource(sourceType, sourceId));
    }

    @Operation(summary = "详情：填进去的值、明细表、Excel 地址、签回件、操作记录、能做的动作")
    @GetMapping("/{id:\\d+}")
    @PreAuthorize("hasAuthority('contract:contract:list')")
    public R<ContractDetailVO> detail(@PathVariable("id") long id) {
        return R.ok(contractService.detail(id));
    }

    @Operation(summary = "生成的 Excel 读成表格数据，在页面里看全文")
    @GetMapping("/{id:\\d+}/excel")
    @PreAuthorize("hasAuthority('contract:contract:list')")
    public R<ExcelPreview.Book> excel(@PathVariable("id") long id) {
        return R.ok(contractService.excel(id));
    }

    @Operation(summary = "生成前预览：每个占位符的值、明细表、待手填项；problems 不空就不能生成")
    @PostMapping("/preview")
    @PreAuthorize("hasAuthority('contract:contract:edit')")
    public R<ContractPreviewVO> preview(@Valid @RequestBody ContractPreviewReq req) {
        return R.ok(contractService.preview(req));
    }

    @Operation(summary = "生成合同（待签回）：单据没审核、供应商不是合作中、没填信用代码、已有有效合同的报 1000")
    @PostMapping
    @PreAuthorize("hasAuthority('contract:contract:edit')")
    @OperLog(module = "合同", action = "生成")
    public R<ContractCreatedVO> create(@Valid @RequestBody ContractPreviewReq req) {
        return R.ok(contractService.create(req));
    }

    @Operation(summary = "上传签回件（整组替换）：待签回 → 已签回；返回新的 version")
    @PutMapping("/{id:\\d+}/signed")
    @PreAuthorize("hasAuthority('contract:contract:edit')")
    @OperLog(module = "合同", action = "签回")
    public R<Integer> sign(@PathVariable("id") long id, @Valid @RequestBody ContractSignReq req) {
        return R.ok(contractService.sign(id, req));
    }

    @Operation(summary = "作废（reason 必填）：之后单据可以重新生成")
    @PostMapping("/{id:\\d+}/void")
    @PreAuthorize("hasAuthority('contract:contract:edit')")
    @OperLog(module = "合同", action = "作废")
    public R<Void> voidContract(@PathVariable("id") long id, @Valid @RequestBody DocActionReq req) {
        contractService.voidContract(id, req);
        return R.ok();
    }
}
