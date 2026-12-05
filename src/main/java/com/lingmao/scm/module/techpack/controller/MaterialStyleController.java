package com.lingmao.scm.module.techpack.controller;

import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.techpack.dto.MaterialStyleQuery;
import com.lingmao.scm.module.techpack.dto.MaterialStyleVO;
import com.lingmao.scm.module.techpack.service.TechPackService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 物料的资料包引用放在 techpack 域，basic 不依赖款式或资料包。 */
@Tag(name = "物料使用情况")
@RestController
@RequestMapping("/api/materials")
@RequiredArgsConstructor
public class MaterialStyleController {
    private final TechPackService techPackService;

    @Operation(summary = "用到此物料的款式：生效和草稿资料包分别列出，按款号、款名搜索；遵循款式品类线范围")
    @GetMapping("/{id:\\d+}/styles")
    @PreAuthorize("hasAuthority('basic:material:list') and hasAuthority('style:style:list')")
    public R<PageResult<MaterialStyleVO>> styles(@PathVariable("id") long id, @Valid MaterialStyleQuery query) {
        return R.ok(techPackService.materialStyles(id, query));
    }
}
