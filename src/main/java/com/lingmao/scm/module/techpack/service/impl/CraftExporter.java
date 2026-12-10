package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.common.pdf.PdfRenderer;
import com.lingmao.scm.module.basic.service.SizeGroupService;
import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.module.system.service.FileService;
import com.lingmao.scm.module.system.service.SysConfigService;
import com.lingmao.scm.module.techpack.dto.BomItemVO;
import com.lingmao.scm.module.techpack.dto.BomSkuVO;
import com.lingmao.scm.module.techpack.dto.CraftContentVO;
import com.lingmao.scm.module.techpack.dto.PackFileVO;
import com.lingmao.scm.module.techpack.dto.PackOwner;
import com.lingmao.scm.module.techpack.entity.PackStatus;
import com.lingmao.scm.module.techpack.entity.TechPack;
import com.lingmao.scm.module.techpack.service.impl.CraftDoc.Cell;
import com.lingmao.scm.module.techpack.service.impl.CraftDoc.Grid;
import com.lingmao.scm.module.techpack.service.impl.PackOwners.Ctx;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 工艺单导出 Excel、PDF（RFC 033 §4.1、§7，docs/api/01 §3.17.3）：按已保存的内容组成 CraftDoc，两种都照它画。
 * 标题按公司标准的标题格式（sys_config craft.title_format，{yy} 款式年份后两位、{season} 季节），logo 取公司标准的 LOGO。
 * 日期：草稿是导出那天，生效的是生效日期；版师是资料包的建立人。
 * 图片读成 data: 地址内嵌（PDF 取不到带签名、要登录的地址）；png、jpg 之外的（webp）和找不到的写一句"在系统里看"，不让整份导出失败
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CraftExporter {

    static final String TITLE_KEY = "craft.title_format";
    static final String DEFAULT_TITLE = "{yy}{season}工艺单";
    static final String LOGO = "LOGO";
    static final String TEMPLATE = "craft-sheet";
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Map<String, String> IMAGE_TYPES = Map.of("jpg", "image/jpeg", "jpeg", "image/jpeg", "png", "image/png");

    private final PdfRenderer pdfRenderer;
    private final FileService fileService;
    private final AttachmentService attachmentService;
    private final SysConfigService sysConfigService;
    private final DictDataService dictDataService;
    private final SizeGroupService sizeGroupService;
    private final JsonMapper json;
    private final Clock clock;

    /** 一版资料包的导出数据。author 是资料包建立人的名字 */
    CraftDoc doc(TechPack pack, Ctx ctx, CraftContentVO craft, String author) {
        PackOwner owner = ctx.owner();
        boolean draft = pack.getStatus() == PackStatus.DRAFT;
        LocalDate date = draft || pack.getPublishTime() == null ? LocalDate.now(clock.withZone(ZONE))
                : pack.getPublishTime().atZoneSameInstant(ZONE).toLocalDate();
        String group = sizeGroupService.getByIds(List.of(owner.sizeGroupId())).values().stream().findFirst()
                .map(g -> g.name()).orElse(null);
        String packing = craft.getPackingMode() == null ? null
                : dictDataService.labels(CraftContents.PACKING_DICT).getOrDefault(craft.getPackingMode(), craft.getPackingMode());
        CraftDoc.Head head = new CraftDoc.Head(title(owner), owner.code(), owner.name(), owner.aliasName(), owner.sampleNo(),
                pack.getStage().versionName(pack.getVersion()), group, ctx.baseSize(), author, date.toString(), draft);
        return CraftDoc.build(head, ctx.sizes(), craft.getSizeChart(), craft.getTexts(), packing);
    }

    /** 标题："{yy}{season}工艺单" → "27春夏工艺单"；没有年份、季节的那一截空着 */
    String title(PackOwner owner) {
        String format = DEFAULT_TITLE;
        String raw = sysConfigService.get(TITLE_KEY);
        if (raw != null) {
            try {
                String configured = json.readValue(raw, String.class);
                if (configured != null && !configured.isBlank()) {
                    format = configured;
                }
            } catch (RuntimeException e) {
                log.warn("工艺单标题格式读不出来，用默认的：{}", e.toString());
            }
        }
        String yy = owner.year() == null ? "" : String.format("%02d", Math.floorMod(owner.year(), 100));
        String season = owner.season() == null ? "" : dictDataService.labels("season").getOrDefault(owner.season(), owner.season());
        return format.replace("{yy}", yy).replace("{season}", season);
    }

    byte[] excel(CraftDoc doc) {
        return CraftExcelWriter.write(doc, excelLogo());
    }

    /** images：资料包的工艺图（CRAFT_IMAGE）；bom：withBom 时的物料清单，null = 不带 */
    byte[] pdf(CraftDoc doc, List<PackFileVO> images, List<BomItemVO> bom) {
        Map<String, String> parts = bom == null ? Map.of() : dictDataService.labels("bom_part");
        Map<String, String> units = bom == null ? Map.of() : dictDataService.labels("unit");
        CraftPdfView view = new CraftPdfView(doc.fileName("pdf"), doc.title(), doc.headLine(), doc.draft(),
                footer(doc), logoUri(), doc.emptyTable(), TableView.of(doc.sizeTable()),
                doc.pages().stream().map(p -> TableView.of(p.grid())).toList(),
                images.stream().map(f -> new ImageView(f.name(), dataUri(f.url()))).toList(),
                bom == null ? null : bom.stream().map(b -> BomLine.of(b, parts, units)).toList());
        return pdfRenderer.render(TEMPLATE, Map.of("v", view));
    }

    private static String footer(CraftDoc doc) {
        int dash = doc.fileBase().indexOf("-工艺单");
        return (dash < 0 ? doc.fileBase() : doc.fileBase().substring(0, dash)).replace('-', ' ').strip().replace(" V", " · V");
    }

    // ---------------------------------------------------------------- 图片

    private Optional<AttachmentVO> logo() {
        return attachmentService.list(BizType.CRAFT_STANDARD, 0, LOGO).stream().findFirst();
    }

    private CraftExcelWriter.Logo excelLogo() {
        Optional<AttachmentVO> logo = logo();
        if (logo.isEmpty()) {
            return null;
        }
        String ext = TechPackFiles.extension(logo.get().url());
        if (!IMAGE_TYPES.containsKey(ext)) {
            return null;
        }
        byte[] data = read(logo.get().url());
        if (data == null) {
            return null;
        }
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(data));
            if (img == null) {
                return null;
            }
            return new CraftExcelWriter.Logo(data, CraftExcelWriter.pictureType(ext.equals("png") ? "png" : "jpeg"),
                    img.getWidth(), img.getHeight());
        } catch (IOException e) {
            log.warn("logo 读不出来，导出不放：{}", e.toString());
            return null;
        }
    }

    private String logoUri() {
        return logo().map(a -> dataUri(a.url())).orElse(null);
    }

    /** 上传的图片读成 data: 地址；不是 png、jpg 的，文件不在了，是 null */
    private String dataUri(String url) {
        String ext = TechPackFiles.extension(url);
        if (!IMAGE_TYPES.containsKey(ext)) {
            return null;
        }
        byte[] data = read(url);
        return data == null ? null : "data:" + IMAGE_TYPES.get(ext) + ";base64," + Base64.getEncoder().encodeToString(data);
    }

    private byte[] read(String url) {
        Optional<Path> path = fileService.localPath(url);
        if (path.isEmpty()) {
            return null;
        }
        try {
            return Files.readAllBytes(path.get());
        } catch (IOException e) {
            log.warn("读图片失败，导出里不放：{}，原因：{}", path.get(), e.toString());
            return null;
        }
    }

    // ---------------------------------------------------------------- 给 PDF 模板的数据（模板按 getter 取）

    @Getter
    @AllArgsConstructor
    public static final class CraftPdfView {
        private final String fileName;
        private final String title;
        private final String headLine;
        private final boolean draft;
        private final String footer;
        private final String logo;
        private final boolean emptyTable;
        private final TableView table;
        private final List<TableView> pages;
        private final List<ImageView> images;
        private final List<BomLine> bom;
    }

    @Getter
    @AllArgsConstructor
    public static final class TableView {
        private final List<String> widths;
        private final List<List<CellView>> head;
        private final List<List<CellView>> body;

        static TableView of(Grid grid) {
            return new TableView(grid.percents(), rows(grid.head()), rows(grid.body()));
        }

        private static List<List<CellView>> rows(List<List<Cell>> rows) {
            return rows.stream().map(r -> r.stream().map(c -> new CellView(c.text(), c.rowSpan(), c.colSpan(), c.kind())).toList())
                    .toList();
        }
    }

    @Getter
    @AllArgsConstructor
    public static final class CellView {
        private final String text;
        private final int rowSpan;
        private final int colSpan;
        private final String cls;
    }

    @Getter
    @AllArgsConstructor
    public static final class ImageView {
        private final String name;
        private final String src;
    }

    /** 物料清单的一行（不带价格） */
    @Getter
    @AllArgsConstructor
    public static final class BomLine {
        private final String part;
        private final String material;
        private final String spec;
        private final String color;
        private final String usage;
        private final String unit;
        private final String supplier;

        static BomLine of(BomItemVO b, Map<String, String> parts, Map<String, String> units) {
            List<BomSkuVO> skus = b.getSkus() == null ? List.of() : b.getSkus();
            String spec = skus.stream().map(BomSkuVO::getSkuSpec).filter(s -> s != null && !s.isBlank())
                    .collect(Collectors.toCollection(LinkedHashSet::new)).stream().collect(Collectors.joining("、"));
            Set<String> colors = new LinkedHashSet<>();
            for (BomSkuVO s : skus) {
                String material = s.getSkuColorName();
                if (material == null || material.isBlank()) {
                    continue;
                }
                colors.add(s.getColorName() == null ? material : s.getColorName() + "：" + material);
            }
            String usage;
            if (b.getSizeUsages() != null && !b.getSizeUsages().isEmpty()) {
                usage = b.getSizeUsages().entrySet().stream().map(e -> e.getKey() + " " + plain(e.getValue()))
                        .collect(Collectors.joining("、"));
            } else {
                usage = plain(b.getUsageQty());
            }
            String material = ((b.getMaterialCode() == null ? "" : b.getMaterialCode() + " ")
                    + (b.getMaterialName() == null ? "" : b.getMaterialName())).strip();
            String part = b.getPart() == null ? "" : parts.getOrDefault(b.getPart(), b.getPart());
            return new BomLine(part, material, spec, String.join("、", colors), usage, b.getUnit() == null ? "" : units.getOrDefault(b.getUnit(), b.getUnit()),
                    b.getSupplierName() == null ? "" : b.getSupplierName());
        }

        private static String plain(BigDecimal v) {
            return v == null ? "" : v.stripTrailingZeros().toPlainString();
        }
    }
}
