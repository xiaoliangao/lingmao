package com.lingmao.scm.module.techpack.controller;

import com.lingmao.scm.common.excel.Excel;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.techpack.dto.CraftImportVO;
import com.lingmao.scm.module.techpack.dto.SizePartOption;
import com.lingmao.scm.module.techpack.dto.SizePartSuggest;
import com.lingmao.scm.module.techpack.service.TechPackCraftService;
import com.lingmao.scm.module.techpack.service.TechPackCraftService.Download;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 资料包的工艺单：从 Excel 认、导出 Excel 和 PDF、部位从哪来（RFC 033，docs/api/01 §3.17） */
@Tag(name = "资料包")
@RestController
@RequestMapping("/api/tech-packs")
@RequiredArgsConstructor
public class TechPackCraftController {

    private final TechPackCraftService craftService;

    @Operation(summary = "从工艺单 Excel 认出尺寸表、工艺说明、包装方式（只解析、不写库；只有草稿能调）")
    @PostMapping(value = "/{id:\\d+}/craft-import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('techpack:pack:edit')")
    public R<CraftImportVO> craftImport(@PathVariable("id") long id, @RequestParam("file") MultipartFile file,
                                        @Parameter(description = "用文件里第几张像尺寸表的表（从 0 起，见返回的 tables），不给 = 0")
                                        @RequestParam(value = "table", required = false) Integer table) {
        if (file == null || file.isEmpty()) {
            throw new BizException("文件不能为空");
        }
        try (InputStream in = file.getInputStream()) {
            return R.ok(craftService.craftImport(id, in, file.getOriginalFilename(), table));
        } catch (IOException e) {
            throw new UncheckedIOException("读取上传的文件失败", e);
        }
    }

    @Operation(summary = "导出工艺单 Excel（尺寸表、车间缝制、后道三页，按已保存的内容）")
    @GetMapping("/{id:\\d+}/craft-excel")
    @PreAuthorize("hasAuthority('techpack:pack:list')")
    public ResponseEntity<byte[]> craftExcel(@PathVariable("id") long id) {
        Download d = craftService.craftExcel(id);
        return Excel.download(d.fileName(), d.content());
    }

    @Operation(summary = "导出工艺单 PDF（三页；withBom 时最后加物料清单，不带价格）")
    @GetMapping("/{id:\\d+}/craft-pdf")
    @PreAuthorize("hasAuthority('techpack:pack:list')")
    public ResponseEntity<byte[]> craftPdf(@PathVariable("id") long id,
                                           @Parameter(description = "带不带物料清单（不带价格），默认不带")
                                           @RequestParam(value = "withBom", defaultValue = "false") boolean withBom) {
        Download d = craftService.craftPdf(id, withBom);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(d.fileName(), StandardCharsets.UTF_8).build().toString())
                .body(d.content());
    }

    @Operation(summary = "加部位的下拉：以前尺寸表里用过的部位（用过的款数倒排，最多 50 个）")
    @GetMapping("/size-parts")
    @PreAuthorize("hasAuthority('techpack:pack:list')")
    public R<List<SizePartOption>> sizeParts(@Parameter(description = "按部位名模糊查，不给 = 全部")
                                             @RequestParam(value = "keyword", required = false) String keyword) {
        return R.ok(craftService.sizeParts(keyword));
    }

    @Operation(summary = "同品类上一款的部位、测量方法、公差（新草稿尺寸表空着时照着带；一款都没有返回 null）")
    @GetMapping("/{id:\\d+}/size-parts-suggest")
    @PreAuthorize("hasAuthority('techpack:pack:list')")
    public R<SizePartSuggest> sizePartsSuggest(@PathVariable("id") long id) {
        return R.ok(craftService.sizePartsSuggest(id));
    }
}
