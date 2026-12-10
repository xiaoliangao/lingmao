package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.common.pdf.PdfRenderer;
import com.lingmao.scm.module.basic.service.SizeGroupService;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.system.dto.DictOption;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.module.system.service.FileService;
import com.lingmao.scm.module.system.service.SysConfigService;
import com.lingmao.scm.module.techpack.dto.BomItemVO;
import com.lingmao.scm.module.techpack.dto.CraftImportVO;
import com.lingmao.scm.module.techpack.dto.CraftTextVO;
import com.lingmao.scm.module.techpack.dto.PackFileVO;
import com.lingmao.scm.module.techpack.dto.SizeChartRowVO;
import com.lingmao.scm.module.techpack.entity.CraftSection;
import com.lingmao.scm.module.techpack.service.impl.CraftContents.Standard;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 工艺单导出（RFC 033 §4.1、§7，docs/api/01 §3.17.3）：Excel 和 PDF 照同一份 CraftDoc 画。
 * 三页；没写的段也列出来；整列空的码去掉；一样的数合成一格、拆开过的断开；超过 8 个码竖排；导出的再导进来一样
 */
class CraftExportTest {

    private static final List<String> LETTERS = List.of("S", "M", "L", "XL");

    /** 三页：尺寸表、车间缝制、后道；表头行每页重复；XL 整列没填就不出；没写的段照样列出段名 */
    @Test
    void excel_threeSheets_emptySectionsListed_emptySizeDropped() {
        CraftDoc doc = doc(false, LETTERS, List.of(row("衣长", "±1", "后中量", 66, 68, 70, null), row("胸围", null, null, 100, 104, 108, null)),
                texts(Map.of(CraftSection.CUT, "顺毛裁剪")), "平铺");
        assertThat(doc.sizes()).containsExactly("S", "M", "L");
        assertThat(doc.fileName("xlsx")).isEqualTo("TS101-V2-工艺单.xlsx");

        try (Workbook wb = CraftBooks.open(CraftExcelWriter.write(doc, null))) {
            assertThat(IntStream.range(0, wb.getNumberOfSheets()).mapToObj(wb::getSheetName)).containsExactly("尺寸表", "车间缝制", "后道");
            Sheet sizes = wb.getSheet("尺寸表");
            assertThat(texts(sizes.getRow(CraftExcelWriter.TABLE_ROW))).containsExactly("部位", "S", "M", "L", "公差", "测量方法");
            CellRangeAddress repeat = sizes.getRepeatingRows();
            assertThat(repeat.getFirstRow()).isEqualTo(CraftExcelWriter.TABLE_ROW);
            assertThat(repeat.getLastRow()).isEqualTo(CraftExcelWriter.TABLE_ROW);
            assertThat(sizes.getRow(CraftExcelWriter.TABLE_ROW + 1).getCell(1).getNumericCellValue()).isEqualTo(66.0);
            assertThat(text(sizes, 1, 0)).startsWith("款号：TS101　　款式名称：测试短袖");
            assertThat(text(sizes, 0, 0)).isEqualTo("27春夏工艺单");

            String sewing = all(wb.getSheet("车间缝制"));
            assertThat(sewing).contains("裁剪要求", "顺毛裁剪", "缝制要求", "部位工艺细则", "做工品质", "注意");
            String finishing = all(wb.getSheet("后道"));
            assertThat(finishing).contains("锁钉要求", "整烫说明", "缝制唛", "洗唛位置", "烫标", "包装方式", "平铺", "包装说明", "注意");
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    /** 一样的数挨着合成一格（"/" 也合），页面上拆开过的码前面断开；草稿的文件名带"-草稿" */
    @Test
    void mergeRunsAndSplits() {
        SizeChartRowVO waist = row("腰围", null, null, 70, 70, 70, 74);
        waist.getSplits().add("L");
        SizeChartRowVO pocket = row("袋盖", null, null, null, null, null, null);
        pocket.getValues().put("S", "/");
        pocket.getValues().put("M", "/");
        pocket.getValues().put("L", new BigDecimal("12"));
        pocket.getValues().put("XL", new BigDecimal("12"));
        CraftDoc doc = doc(true, LETTERS, List.of(waist, pocket), texts(Map.of()), null);
        assertThat(doc.fileName("pdf")).isEqualTo("TS101-V2-工艺单-草稿.pdf");
        assertThat(CraftDoc.runs(waist, LETTERS)).extracting(CraftDoc.Run::from, CraftDoc.Run::to)
                .containsExactly(tuple(0, 1), tuple(2, 2),
                        tuple(3, 3));

        try (Workbook wb = CraftBooks.open(CraftExcelWriter.write(doc, null))) {
            List<String> merged = wb.getSheet("尺寸表").getMergedRegions().stream()
                    .filter(m -> m.getFirstRow() > CraftExcelWriter.TABLE_ROW).map(CellRangeAddress::formatAsString).toList();
            // 第 6 行腰围 S–M 合一格，第 7 行袋盖 S–M 的 "/"、L–XL 的 12 各合一格
            assertThat(merged).containsExactlyInAnyOrder("B6:C6", "B7:C7", "D7:E7");
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    /** 超过 8 个码竖排：一行一个码，一列一个部位，下面是公差、测量方法两行；基码那格标出来 */
    @Test
    void verticalWhenMoreThanEightSizes() {
        List<String> sizes = List.of("155/76", "160/80", "165/84", "170/88", "175/92", "180/96", "185/100", "190/104", "195/108");
        CraftDoc doc = doc(false, sizes, List.of(rowOf("衣长", "±1", "后中量", sizes, 60), rowOf("胸围", "+1/-0.5", null, sizes, 90)),
                texts(Map.of()), null);
        assertThat(doc.vertical()).isTrue();
        try (Workbook wb = CraftBooks.open(CraftExcelWriter.write(doc, null))) {
            Sheet sheet = wb.getSheet("尺寸表");
            assertThat(texts(sheet.getRow(CraftExcelWriter.TABLE_ROW))).containsExactly("尺码", "衣长", "胸围");
            assertThat(text(sheet, CraftExcelWriter.TABLE_ROW + 1, 0)).isEqualTo("155/76");
            assertThat(text(sheet, CraftExcelWriter.TABLE_ROW + 10, 0)).isEqualTo("公差");
            assertThat(text(sheet, CraftExcelWriter.TABLE_ROW + 10, 2)).isEqualTo("+1/-0.5");
            assertThat(text(sheet, CraftExcelWriter.TABLE_ROW + 11, 1)).isEqualTo("后中量");
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    /** 导出的 Excel 再导进来（横排、竖排）：部位、数、公差、测量方法、"/"、工艺说明、包装方式、款号都一样 */
    @Test
    void roundTripThroughImport() {
        SizeChartRowVO length = row("衣长", "±1", "后中量", 66, 68, 70, 72);
        SizeChartRowVO sleeve = row("袖长", "+1/-0.5", null, null, 20, 20.5, 21);
        sleeve.getValues().put("S", "/");
        List<CraftTextVO> texts = texts(Map.of(CraftSection.SEW, "针距 3cm 12 针\n明线 0.1cm", CraftSection.NOTE, "注意色差"));
        assertRoundTrip(doc(false, LETTERS, List.of(length, sleeve), texts, "平铺"), LETTERS, "H");

        List<String> many = List.of("S", "M", "L", "XL", "2XL", "3XL", "4XL", "5XL", "6XL");
        assertRoundTrip(doc(false, many, List.of(rowOf("衣长", "±1", "后中量", many, 66), rowOf("胸围", "+1/-0.5", null, many, 100)),
                texts, "平铺"), many, "V");
    }

    /** PDF：生成得出来、读得出中文；草稿每页页脚"草稿，以生效版为准"；带物料清单时加一页，不带价格；webp 图写"在系统里看" */
    @Test
    void pdf_chineseDraftFooterAndBomWithoutPrice() throws IOException {
        DictDataService dicts = mock(DictDataService.class);
        when(dicts.labels("bom_part")).thenReturn(Map.of("BODY", "大身"));
        when(dicts.labels("unit")).thenReturn(Map.of("METER", "米"));
        AttachmentService attachments = mock(AttachmentService.class);
        CraftExporter exporter = new CraftExporter(new PdfRenderer("dev/fonts"), mock(FileService.class), attachments,
                mock(SysConfigService.class), dicts, mock(SizeGroupService.class), JsonMapper.builder().build(), Clock.systemUTC());
        BomItemVO fabric = new BomItemVO();
        fabric.setPart("BODY");
        fabric.setMaterialCode("ML001");
        fabric.setMaterialName("测试棉布");
        fabric.setUsageQty(new BigDecimal("1.25"));
        fabric.setUnit("METER");
        fabric.setRefPrice(new BigDecimal("37.77"));
        fabric.setUnitCost(new BigDecimal("48.88"));
        fabric.setSkus(List.of());

        CraftDoc draft = doc(true, LETTERS, List.of(row("衣长", "±1", "后中量", 66, 68, 70, 72)),
                texts(Map.of(CraftSection.SEW, "针距 3cm 12 针")), "平铺");
        byte[] pdf = exporter.pdf(draft, List.of(new PackFileVO(1L, TechPackFiles.CRAFT_IMAGE, "/files/x.webp", null, "前片.webp", 1L)),
                List.of(fabric));
        String text = text(pdf);
        assertThat(text).contains("27春夏工艺单", "尺寸表（单位 cm）", "衣长", "后中量", "针距 3cm 12 针", "包装方式", "平铺",
                "草稿，以生效版为准", "前片.webp 在系统里看", "物料清单", "测试棉布", "大身", "1.25", "米");
        assertThat(text).doesNotContain("37.77", "48.88");
        try (PDDocument loaded = Loader.loadPDF(pdf)) {
            assertThat(loaded.getNumberOfPages()).isGreaterThanOrEqualTo(4);
        }

        CraftDoc published = doc(false, LETTERS, List.of(), texts(Map.of()), null);
        String plain = text(exporter.pdf(published, List.of(), null));
        assertThat(plain).contains("尺寸表没填").doesNotContain("草稿，以生效版为准", "物料清单");
    }

    // ---------------------------------------------------------------- 工具

    private static void assertRoundTrip(CraftDoc doc, List<String> sizes, String direction) {
        DictDataService dicts = mock(DictDataService.class);
        when(dicts.listByType(CraftContents.PACKING_DICT)).thenReturn(List.of(new DictOption("平铺", "FLAT", 1)));
        SizeGroupService groups = mock(SizeGroupService.class);
        when(groups.getById(anyLong())).thenReturn(new com.lingmao.scm.module.basic.dto.SizeGroupVO(1L, "测试", null, 1, sizes));
        CraftImporter importer = new CraftImporter(groups, dicts);
        try (Workbook wb = CraftBooks.open(CraftExcelWriter.write(doc, null))) {
            CraftImportVO vo = importer.parse(wb, doc.fileName("xlsx"), null, new CraftImporter.Target("TS101", 1L, sizes),
                    new Standard(Map.of(), null, null));
            assertThat(vo.getDirection()).isEqualTo(direction);
            assertThat(vo.getCode()).isEqualTo("TS101");
            assertThat(vo.getName()).isEqualTo("测试短袖");
            assertThat(vo.getSizeGroup().getStatus()).isEqualTo("MATCH");
            List<SizeChartRowVO> expected = ROWS.get(doc);
            assertThat(vo.getSizeChart()).hasSameSizeAs(expected);
            for (int i = 0; i < expected.size(); i++) {
                CraftImportVO.Row got = vo.getSizeChart().get(i);
                SizeChartRowVO want = expected.get(i);
                assertThat(got.getPart()).isEqualTo(want.getPart());
                assertThat(got.getValues()).isEqualTo(want.getValues());
                assertThat(got.getTolPlus()).isEqualTo(want.getTolPlus());
                assertThat(got.getTolMinus()).isEqualTo(want.getTolMinus());
                assertThat(got.getMethod()).isEqualTo(want.getMethod());
            }
            assertThat(vo.getTexts()).filteredOn(t -> !t.getContent().isEmpty())
                    .extracting(CraftTextVO::getSection, CraftTextVO::getContent)
                    .containsExactly(tuple("SEW", "针距 3cm 12 针\n明线 0.1cm"),
                            tuple("NOTE", "注意色差"));
            assertThat(vo.getPackingMode()).isEqualTo("FLAT");
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    /** 拼 doc 时用的部位（CraftDoc 只留了格子），导回来按它对 */
    private static final Map<CraftDoc, List<SizeChartRowVO>> ROWS = new java.util.IdentityHashMap<>();

    private static CraftDoc doc(boolean draft, List<String> sizes, List<SizeChartRowVO> rows, List<CraftTextVO> texts, String packing) {
        CraftDoc.Head head = new CraftDoc.Head("27春夏工艺单", "TS101", "测试短袖", null, null, "V2", "测试尺码", sizes.get(sizes.size() / 2),
                "版师甲", "2026-12-10", draft);
        CraftDoc doc = CraftDoc.build(head, sizes, rows, texts, packing);
        ROWS.put(doc, rows);
        return doc;
    }

    private static SizeChartRowVO row(String part, String tol, String method, Number... values) {
        SizeChartRowVO row = new SizeChartRowVO();
        row.setPart(part);
        row.setMethod(method);
        tol(row, tol);
        for (int i = 0; i < values.length; i++) {
            if (values[i] != null) {
                row.getValues().put(LETTERS.get(i), CraftSheetReader.round2(new BigDecimal(values[i].toString())));
            }
        }
        return row;
    }

    private static SizeChartRowVO rowOf(String part, String tol, String method, List<String> sizes, int start) {
        SizeChartRowVO row = new SizeChartRowVO();
        row.setPart(part);
        row.setMethod(method);
        tol(row, tol);
        for (int i = 0; i < sizes.size(); i++) {
            row.getValues().put(sizes.get(i), new BigDecimal(start + 2 * i));
        }
        return row;
    }

    private static void tol(SizeChartRowVO row, String tol) {
        if (tol == null) {
            return;
        }
        CraftSheetReader.Tol t = CraftSheetReader.parseTol(tol);
        row.setTolPlus(t.plus());
        row.setTolMinus(t.minus());
    }

    /** 11 段，给了的有字，别的空着 */
    private static List<CraftTextVO> texts(Map<CraftSection, String> given) {
        List<CraftTextVO> out = new ArrayList<>();
        for (CraftSection s : CraftSection.values()) {
            out.add(new CraftTextVO(s.name(), given.getOrDefault(s, ""), false));
        }
        return out;
    }

    private static List<String> texts(Row row) {
        DataFormatter f = new DataFormatter();
        List<String> out = new ArrayList<>();
        row.forEach(c -> out.add(f.formatCellValue(c)));
        return out;
    }

    private static String text(Sheet sheet, int r, int c) {
        return new DataFormatter().formatCellValue(sheet.getRow(r).getCell(c));
    }

    private static String all(Sheet sheet) {
        DataFormatter f = new DataFormatter();
        StringBuilder sb = new StringBuilder();
        sheet.forEach(r -> r.forEach(c -> sb.append(f.formatCellValue(c)).append('|')));
        return sb.toString();
    }

    private static String text(byte[] pdf) throws IOException {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(doc);
        }
    }
}
