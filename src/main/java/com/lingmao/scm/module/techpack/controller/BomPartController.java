package com.lingmao.scm.module.techpack.controller;

import com.lingmao.scm.common.log.OperLog;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.module.techpack.dto.BomPartCreateReq;
import com.lingmao.scm.module.techpack.dto.BomPartUpdateReq;
import com.lingmao.scm.module.techpack.dto.BomPartVO;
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
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "BOM 部位")
@RestController
@RequestMapping("/api/bom-parts")
@RequiredArgsConstructor
public class BomPartController {
    private static final String TYPE = "bom_part";
    private final DictDataService dictDataService;

    /**
     * 新部位的选项。
     * @param value 自动生成、创建后不变的存储值
     * @param label 显示名称
     */
    public record PartOption(String value, String label) { }

    @Operation(summary = "全部 BOM 部位（含停用），按排序和存储值排列")
    @GetMapping
    @PreAuthorize("hasAuthority('basic:basics:list')")
    public R<List<BomPartVO>> list() {
        return R.ok(dictDataService.listOptions(TYPE).stream()
                .map(d -> new BomPartVO(d.getValue(), d.getLabel(), d.getSort(), d.getStatus(), d.getBuiltin())).toList());
    }

    @Operation(summary = "新增 BOM 部位，同名（含停用）报错")
    @PostMapping
    @PreAuthorize("hasAuthority('basic:basics:add')")
    @OperLog(module = "BOM 部位", action = "新增")
    public R<PartOption> create(@Valid @RequestBody BomPartCreateReq req) {
        var option = dictDataService.createOption(TYPE, req.label(), req.sort(), "部位");
        return R.ok(new PartOption(option.value(), option.label()));
    }

    @Operation(summary = "修改 BOM 部位名称和排序（内置项也能改名）")
    @PutMapping("/{value}")
    @PreAuthorize("hasAuthority('basic:basics:edit')")
    @OperLog(module = "BOM 部位", action = "修改")
    public R<Void> update(@PathVariable String value, @Valid @RequestBody BomPartUpdateReq req) {
        dictDataService.updateOption(TYPE, value, req.label(), req.sort(), "部位");
        return R.ok();
    }

    @Operation(summary = "启用 BOM 部位")
    @PostMapping("/{value}/enable")
    @PreAuthorize("hasAuthority('basic:basics:edit')")
    @OperLog(module = "BOM 部位", action = "启用")
    public R<Void> enable(@PathVariable String value) {
        dictDataService.setOptionStatus(TYPE, value, 1);
        return R.ok();
    }

    @Operation(summary = "停用 BOM 部位，已有 BOM 行保留原值")
    @PostMapping("/{value}/disable")
    @PreAuthorize("hasAuthority('basic:basics:edit')")
    @OperLog(module = "BOM 部位", action = "停用")
    public R<Void> disable(@PathVariable String value) {
        dictDataService.setOptionStatus(TYPE, value, 0);
        return R.ok();
    }
}
