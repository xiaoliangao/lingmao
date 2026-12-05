package com.lingmao.scm.module.dev.controller;

import com.lingmao.scm.common.log.OperLog;
import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.dev.dto.SampleColorAlias;
import com.lingmao.scm.module.dev.dto.SampleCreatedVO;
import com.lingmao.scm.module.dev.dto.SampleDetailVO;
import com.lingmao.scm.module.dev.dto.SampleQuery;
import com.lingmao.scm.module.dev.dto.SampleRowVO;
import com.lingmao.scm.module.dev.dto.SampleSaveReq;
import com.lingmao.scm.module.dev.dto.SampleStyleDraft;
import com.lingmao.scm.module.dev.service.SampleService;
import com.lingmao.scm.module.style.dto.StyleCreateReq;
import com.lingmao.scm.module.style.dto.StyleCreateResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 样衣（研发打样精简版，RFC 021，PRD §6.3，docs/api/12） */
@Tag(name = "样衣")
@RestController
@RequestMapping("/api/samples")
@RequiredArgsConstructor
public class SampleController {

    private final SampleService sampleService;

    @Operation(summary = "样衣列表，新的在前；带主图、转出了几个款")
    @GetMapping
    @PreAuthorize("hasAuthority('dev:sample:list')")
    public R<PageResult<SampleRowVO>> page(@Valid SampleQuery query) {
        return R.ok(sampleService.page(query));
    }

    @Operation(summary = "最近使用的样衣颜色名，最多十个")
    @GetMapping("/color-names")
    @PreAuthorize("hasAuthority('dev:sample:list')")
    public R<List<String>> colorNames(@RequestParam long colorId) {
        return R.ok(sampleService.colorNames(colorId));
    }

    @Operation(summary = "所有样衣上给颜色起过的名字，选颜色时按名字搜用")
    @GetMapping("/color-aliases")
    @PreAuthorize("hasAuthority('dev:sample:list')")
    public R<List<SampleColorAlias>> colorAliases() {
        return R.ok(sampleService.colorAliases());
    }

    @Operation(summary = "样衣详情：颜色、图片、转出的款式、能做的动作、操作记录")
    @GetMapping("/{id:\\d+}")
    @PreAuthorize("hasAuthority('dev:sample:list')")
    public R<SampleDetailVO> detail(@PathVariable("id") long id) {
        return R.ok(sampleService.detail(id));
    }

    @Operation(summary = "新建样衣（自动编 YY 号，开发中）")
    @PostMapping
    @PreAuthorize("hasAuthority('dev:sample:edit')")
    @OperLog(module = "样衣", action = "新建")
    public R<SampleCreatedVO> create(@Valid @RequestBody SampleSaveReq req) {
        return R.ok(sampleService.create(req));
    }

    @Operation(summary = "修改样衣（整体覆盖，颜色整组替换；要带 version），返回新的 version")
    @PutMapping("/{id:\\d+}")
    @PreAuthorize("hasAuthority('dev:sample:edit')")
    @OperLog(module = "样衣", action = "修改")
    public R<Integer> update(@PathVariable("id") long id, @Valid @RequestBody SampleSaveReq req) {
        return R.ok(sampleService.update(id, req));
    }

    @Operation(summary = "删除样衣：转过款的不能删（1005），只能淘汰")
    @DeleteMapping("/{id:\\d+}")
    @PreAuthorize("hasAuthority('dev:sample:edit')")
    @OperLog(module = "样衣", action = "删除")
    public R<Void> delete(@PathVariable("id") long id) {
        sampleService.delete(id);
        return R.ok();
    }

    @Operation(summary = "淘汰样衣，reason 必填；已经转出的款式不受影响")
    @PostMapping("/{id:\\d+}/eliminate")
    @PreAuthorize("hasAuthority('dev:sample:edit')")
    @OperLog(module = "样衣", action = "淘汰")
    public R<Void> eliminate(@PathVariable("id") long id, @Valid @RequestBody DocActionReq req) {
        sampleService.eliminate(id, req);
        return R.ok();
    }

    @Operation(summary = "恢复淘汰的样衣：转过款的回到已转款，没转过的回到开发中")
    @PostMapping("/{id:\\d+}/restore")
    @PreAuthorize("hasAuthority('dev:sample:edit')")
    @OperLog(module = "样衣", action = "恢复")
    public R<Void> restore(@PathVariable("id") long id, @Valid @RequestBody DocActionReq req) {
        sampleService.restore(id, req);
        return R.ok();
    }

    @Operation(summary = "换样衣图片（整组替换，第一张是主图）")
    @PutMapping("/{id:\\d+}/images")
    @PreAuthorize("hasAuthority('dev:sample:edit')")
    @OperLog(module = "样衣", action = "换图")
    public R<List<AttachmentVO>> replaceImages(@PathVariable("id") long id, @RequestBody List<@Valid AttachmentReq> files) {
        return R.ok(sampleService.replaceImages(id, files));
    }

    @Operation(summary = "转成款式的预填：样衣的字段和下拉要显示的名字；停用的品类、尺码组是 null，停用的颜色不带")
    @GetMapping("/{id:\\d+}/style-draft")
    @PreAuthorize("hasAuthority('dev:sample:convert')")
    public R<SampleStyleDraft> styleDraft(@PathVariable("id") long id) {
        return R.ok(sampleService.styleDraft(id));
    }

    @Operation(summary = "转成款式：请求体同新建款式；建好款式、记下样衣编号，样衣变已转款（能转几次）")
    @PostMapping("/{id:\\d+}/convert")
    @PreAuthorize("hasAuthority('dev:sample:convert')")
    @OperLog(module = "样衣", action = "转成款式")
    public R<StyleCreateResult> convert(@PathVariable("id") long id, @Valid @RequestBody StyleCreateReq req) {
        return R.ok(sampleService.convert(id, req));
    }
}
