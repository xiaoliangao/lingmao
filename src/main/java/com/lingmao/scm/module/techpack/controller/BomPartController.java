package com.lingmao.scm.module.techpack.controller;

import com.lingmao.scm.common.log.OperLog;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.system.entity.DictData;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.module.system.service.UserService;
import com.lingmao.scm.module.techpack.dto.BomPartCreateReq;
import com.lingmao.scm.module.techpack.dto.BomPartOption;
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
import java.util.Map;
import java.util.Objects;

@Tag(name = "BOM 部位")
@RestController
@RequestMapping("/api/bom-parts")
@RequiredArgsConstructor
public class BomPartController {
    private static final String TYPE = "bom_part";
    private final DictDataService dictDataService;
    private final UserService userService;

    @Operation(summary = "全部 BOM 部位（含停用），按排序和存储值排列")
    @GetMapping
    @PreAuthorize("hasAuthority('basic:basics:list')")
    public R<List<BomPartVO>> list() {
        List<DictData> parts = dictDataService.listOptions(TYPE);
        Map<Long, String> names = userService.nicknames(parts.stream()
                .filter(d -> !Boolean.TRUE.equals(d.getBuiltin()))
                .map(DictData::getCreateBy).filter(Objects::nonNull).distinct().toList());
        return R.ok(parts.stream()
                .map(d -> new BomPartVO(d.getValue(), d.getLabel(), d.getSort(), d.getStatus(), d.getBuiltin(),
                        d.getCreateBy() == null || Boolean.TRUE.equals(d.getBuiltin()) ? null : names.get(d.getCreateBy()),
                        d.getCreateTime())).toList());
    }

    @Operation(summary = "新增 BOM 部位，同名（含停用）报错")
    @PostMapping
    @PreAuthorize("hasAuthority('basic:basics:add')")
    @OperLog(module = "BOM 部位", action = "新增")
    public R<BomPartOption> create(@Valid @RequestBody BomPartCreateReq req) {
        var option = dictDataService.createOption(TYPE, req.getLabel(), req.getSort(), "部位");
        return R.ok(new BomPartOption(option.value(), option.label()));
    }

    @Operation(summary = "修改 BOM 部位名称和排序（内置项也能改名）")
    @PutMapping("/{value}")
    @PreAuthorize("hasAuthority('basic:basics:edit')")
    @OperLog(module = "BOM 部位", action = "修改")
    public R<Void> update(@PathVariable String value, @Valid @RequestBody BomPartUpdateReq req) {
        dictDataService.updateOption(TYPE, value, req.getLabel(), req.getSort(), "部位");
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
