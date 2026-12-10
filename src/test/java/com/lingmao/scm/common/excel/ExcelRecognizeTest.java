package com.lingmao.scm.common.excel;

import com.lingmao.scm.common.exception.BizException;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 认表（RFC 034 §2.1、§4）：表头在哪一行、列怎么对、哪些行跳过、几张表怎么认页。
 * 文件都在代码里现做（真文件不进仓库）
 */
class ExcelRecognizeTest {

    @Data
    @NoArgsConstructor
    static class Supplier {
        private String code;
        private String name;
        private String contact;
        private String phone;
        private BigDecimal amount;
        private LocalDate date;
    }

    @Data
    @NoArgsConstructor
    static class Bank {
        private String code;
        private String account;
    }

    /** 编码、名称必填；名称的别名"厂商"、联系电话的别名"联系人电话"；"创建人"是领猫导出里有、不导的列 */
    private static ExcelSchema<Supplier> schema() {
        return ExcelSchema.of("供应商", Supplier::new,
                        ExcelColumn.text("编码", Supplier::getCode, Supplier::setCode).required().code(),
                        ExcelColumn.text("名称", Supplier::getName, Supplier::setName).required().aliases("厂商"),
                        ExcelColumn.text("联系人", Supplier::getContact, Supplier::setContact),
                        ExcelColumn.text("联系电话", Supplier::getPhone, Supplier::setPhone).aliases("联系人电话"),
                        ExcelColumn.decimal("金额", 2, Supplier::getAmount, Supplier::setAmount),
                        ExcelColumn.date("日期", Supplier::getDate, Supplier::setDate))
                .ignore("创建人");
    }

    private static ExcelSchema<Bank> bankSchema() {
        return ExcelSchema.of("银行账户", Bank::new,
                ExcelColumn.text("编码", Bank::getCode, Bank::setCode).required().code(),
                ExcelColumn.text("账号", Bank::getAccount, Bank::setAccount).required());
    }

    /**
     * 规则：表头前面有标题、导出时间这几行也认得出（前 30 行里对上最多的一行）；列名带（必填）（元）、全角冒号的照样对上；
     * 别名（厂商 → 名称）、唯一包含（交货日期 → 日期）对得上；没对上的列、认识不导的列都不报错，在提示里分开列；
     * 空行跳过，合计行跳过、记下来；行号是 Excel 里的行号
     */
    @Test
    void titleRows_notes_aliasContainment_skippedRows() throws IOException {
        byte[] file = xlsx(book -> {
            Sheet sheet = book.createSheet("Sheet1");
            put(sheet, 0, "××供应商资料");
            sheet.addMergedRegion(new CellRangeAddress(0, 0, 0, 7));
            put(sheet, 1, "导出时间：2026-12-01");
            put(sheet, 2, "编码（必填）", "厂商", "联系人：", "联系电话（选填）", "金额（元）", "交货日期", "备注", "创建人");
            put(sheet, 3, "S01", "甲厂", "小王", "138", 12.5, "2026-12-01", "x", "管理员");
            put(sheet, 5, "S02", "乙厂", null, null, 3, null, null, null);
            put(sheet, 6, "合计", null, null, null, 15.5, null, null, null);
        });

        try (ImportSource source = ImportSource.preview(xlsx(file), ImportPreviewOptions.AUTO)) {
            ImportPreview preview = source.runPreview(() -> source.read(schema()).dataOrThrow());

            assertThat(preview.errors()).isEmpty();
            ImportPreviewSheet sheet = preview.sheets().getFirst();
            assertThat(sheet.sourceSheet()).isEqualTo("Sheet1");
            assertThat(sheet.headerRow()).isEqualTo(3);
            assertThat(sheet.columns()).extracting(ImportSourceColumn::header, ImportSourceColumn::field).containsExactly(
                    tuple("编码（必填）", "编码"),
                    tuple("厂商", "名称"),
                    tuple("联系人：", "联系人"),
                    tuple("联系电话（选填）", "联系电话"),
                    tuple("金额（元）", "金额"),
                    tuple("交货日期", "日期"),
                    tuple("备注", null),
                    tuple("创建人", null));
            assertThat(sheet.rows()).extracting(ImportPreviewRow::row).containsExactly(4, 6);
            assertThat(sheet.rows().getFirst().cells()).containsEntry("金额", "12.5").containsEntry("日期", "2026-12-01");
            assertThat(sheet.skipped()).containsExactly(new ImportPreviewSheet.Skipped(7, "合计"));
            assertThat(sheet.fields()).extracting(ImportField::name).containsExactly("编码", "名称", "联系人", "联系电话", "金额", "日期");
            assertThat(preview.notes()).extracting(ImportPreview.Note::text).contains(
                    "认的是「Sheet1」这一页，第 3 行是表头",
                    "对上 6 列；认识、不导的列：创建人；没用上的列：备注",
                    "跳过第 7 行（合计）");
        }
        try (ImportSource source = ImportSource.file(xlsx(file))) {
            assertThat(source.read(schema()).dataOrThrow()).extracting(Supplier::getCode, Supplier::getAmount)
                    .containsExactly(tuple("S01", new BigDecimal("12.5")),
                            tuple("S02", new BigDecimal("3")));
        }
    }

    /**
     * 规则：包含着对只在只有一个字段包含得上时算："联系"两个字段都包含，不对；缺了的必填列不报"缺列"，
     * 是每一行"必填"（页面上能挑一列对上或者直接填）
     */
    @Test
    void ambiguousContainment_notMatched_missingRequiredReportedPerRow() throws IOException {
        byte[] file = xlsx(book -> {
            Sheet sheet = book.createSheet("数据");
            put(sheet, 0, "编码", "联系", "金额");
            put(sheet, 1, "S01", "小王", 1);
        });

        try (ImportSource source = ImportSource.preview(xlsx(file), ImportPreviewOptions.AUTO)) {
            ImportPreview preview = source.runPreview(() -> source.read(schema()).dataOrThrow());

            assertThat(preview.sheets().getFirst().columns()).contains(new ImportSourceColumn(1, "联系", null));
            assertThat(preview.errors()).containsExactly(new ImportError(null, 2, "名称", "必填"));
            assertThat(preview.notes()).extracting(ImportPreview.Note::text).anySatisfy(t -> assertThat(t).startsWith("缺必填的列：名称"));
        }
    }

    /**
     * 规则：两行表头。上一行横着合并的"联系人"是分组，下一行的"名字"拿"联系人名字"再对一次；竖着合并占两行的"编码"算下一行的字。
     * 数据里竖着合并的格子，合并区里每一行都取左上角的值
     */
    @Test
    void twoRowHeader_andVerticalMergeInData() throws IOException {
        byte[] file = xlsx(book -> {
            Sheet sheet = book.createSheet("Sheet1");
            put(sheet, 0, "编码", "名称", "联系人", null, "金额");
            put(sheet, 1, null, null, "名字", "电话", null);
            sheet.addMergedRegion(new CellRangeAddress(0, 1, 0, 0));
            sheet.addMergedRegion(new CellRangeAddress(0, 1, 1, 1));
            sheet.addMergedRegion(new CellRangeAddress(0, 0, 2, 3));
            sheet.addMergedRegion(new CellRangeAddress(0, 1, 4, 4));
            put(sheet, 2, "S01", "甲厂", "小王", "138", 1);
            put(sheet, 3, "S02", null, "小李", null, 2);
            put(sheet, 4, "S03", null, null, null, 3);
            sheet.addMergedRegion(new CellRangeAddress(2, 4, 1, 1));
        });

        try (ImportSource source = ImportSource.preview(xlsx(file), ImportPreviewOptions.AUTO)) {
            ImportPreview preview = source.runPreview(() -> source.read(schema()).dataOrThrow());

            ImportPreviewSheet sheet = preview.sheets().getFirst();
            assertThat(preview.errors()).isEmpty();
            assertThat(sheet.headerRow()).isEqualTo(2);
            assertThat(sheet.columns()).extracting(ImportSourceColumn::header, ImportSourceColumn::field).contains(
                    tuple("编码", "编码"),
                    tuple("联系人 / 名字", "联系人"),
                    tuple("联系人 / 电话", "联系电话"),
                    tuple("金额", "金额"));
            assertThat(sheet.rows()).extracting(row -> row.cells().get("名称")).containsExactly("甲厂", "甲厂", "甲厂");
            assertThat(preview.notes()).extracting(ImportPreview.Note::text).contains("认的是「Sheet1」这一页，第 2 行是表头（两行表头）");
        }
    }

    /**
     * 规则：公式格取 Excel 存下的结果；手敲的 = 开头的字照样拦（防公式注入）；我们导出时加的英文单引号还原；
     * 公式没算出来的错误值（#N/A）报清楚
     */
    @Test
    void formulaResult_typedFormulaBlocked_quoteRestored() throws IOException {
        byte[] file = xlsx(book -> {
            Sheet sheet = book.createSheet("数据");
            put(sheet, 0, "编码", "名称", "联系人", "金额");
            put(sheet, 1, "S01", "=HYPERLINK(\"x\")", "'=小王", null);
            sheet.getRow(1).createCell(3).setCellFormula("10+2.5");
            put(sheet, 2, "S02", "乙厂", null, null);
            sheet.getRow(2).createCell(3).setCellFormula("NA()");
            book.getCreationHelper().createFormulaEvaluator().evaluateAll();
        });

        try (ImportSource source = ImportSource.preview(xlsx(file), ImportPreviewOptions.AUTO)) {
            ImportPreview preview = source.runPreview(() -> source.read(schema()).dataOrThrow());

            assertThat(preview.sheets().getFirst().rows().getFirst().cells()).containsEntry("金额", "12.5").containsEntry("联系人", "'=小王");
            assertThat(preview.errors()).extracting(ImportError::row, ImportError::column).containsExactly(
                    tuple(2, "名称"), tuple(3, "金额"));
            assertThat(preview.errors().get(0).message()).startsWith("以 = + - @ 开头的字");
            assertThat(preview.errors().get(1).message()).contains("#N/A");
        }
        byte[] fixed = xlsx(book -> {
            Sheet sheet = book.createSheet("数据");
            put(sheet, 0, "编码", "名称", "联系人", "金额");
            put(sheet, 1, "S01", "甲厂", "'=小王", null);
            sheet.getRow(1).createCell(3).setCellFormula("10+2.5");
            book.getCreationHelper().createFormulaEvaluator().evaluateAll();
        });
        try (ImportSource source = ImportSource.file(xlsx(fixed))) {
            assertThat(source.read(schema()).dataOrThrow()).singleElement().satisfies(row -> {
                assertThat(row.getContact()).isEqualTo("=小王");
                assertThat(row.getAmount()).isEqualByComparingTo("12.5");
            });
        }
    }

    /** 规则：一张表的导入，几页里挑表头对上最多的那页；options 指定了页就用那页，mapping 盖过自动对的结果 */
    @Test
    void singleTable_bestPage_andOptions() throws IOException {
        byte[] file = xlsx(book -> {
            put(book.createSheet("说明"), 0, "这是说明");
            Sheet few = book.createSheet("旧的");
            put(few, 0, "编码", "名称");
            put(few, 1, "OLD", "旧厂");
            Sheet many = book.createSheet("新的");
            put(many, 0, "编码", "名称", "联系人", "电话2");
            put(many, 1, "S01", "甲厂", "小王", "139");
        });

        try (ImportSource source = ImportSource.preview(xlsx(file), ImportPreviewOptions.AUTO)) {
            ImportPreview preview = source.runPreview(() -> source.read(schema()).dataOrThrow());
            assertThat(preview.sheets().getFirst().sourceSheet()).isEqualTo("新的");
            assertThat(preview.sheets().getFirst().otherSheets()).containsExactly("说明", "旧的");
        }

        ImportPreviewOptions options = ImportPreviewOptions.parse("""
                {"sheets": {"": {"sourceSheet": "新的", "mapping": {"联系电话": 3, "联系人": null}}}}""");
        try (ImportSource source = ImportSource.preview(xlsx(file), options)) {
            ImportPreview preview = source.runPreview(() -> source.read(schema()).dataOrThrow());
            assertThat(preview.sheets().getFirst().rows().getFirst().cells())
                    .containsEntry("联系电话", "139").doesNotContainKey("联系人");
        }
        try (ImportSource source = ImportSource.preview(xlsx(file), ImportPreviewOptions.parse("""
                {"sheets": {"": {"sourceSheet": "旧的"}}}"""))) {
            ImportPreview preview = source.runPreview(() -> source.read(schema()).dataOrThrow());
            assertThat(preview.sheets().getFirst().rows()).singleElement().satisfies(row -> assertThat(row.cells()).containsEntry("编码", "OLD"));
        }
        assertThatThrownBy(() -> ImportPreviewOptions.parse("{\"sheet\": {}}"))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(400));
    }

    /**
     * 规则：几张表的导入先按页名认（顺序无所谓），页名对不上的在没认走的页里按列挑；options.sourceSheet 指定页；
     * 必须有的表找不到算一处问题（行号 0）
     */
    @Test
    void book_byNameThenByColumns_andSourceSheet() throws IOException {
        byte[] file = xlsx(book -> {
            Sheet banks = book.createSheet("账户");
            put(banks, 0, "编码", "账号");
            put(banks, 1, "S01", "6222");
            Sheet main = book.createSheet("供应商");
            put(main, 0, "编码", "名称");
            put(main, 1, "S01", "甲厂");
        });

        try (ImportSource source = ImportSource.preview(xlsx(file), ImportPreviewOptions.AUTO);
             ExcelBook book = source.book("供应商", "银行账户")) {
            ImportPreview preview = source.runPreview(() -> {
                book.sheet(schema());
                book.sheet(bankSchema());
                book.throwIfInvalid();
                return null;
            });
            assertThat(preview.errors()).isEmpty();
            assertThat(preview.sheets()).extracting(ImportPreviewSheet::name, ImportPreviewSheet::sourceSheet).containsExactly(
                    tuple("供应商", "供应商"), tuple("银行账户", "账户"));
            assertThat(preview.notes()).extracting(ImportPreview.Note::text).contains("「银行账户」认的是文件里的「账户」这一页，第 1 行是表头");
        }

        byte[] onlyMain = xlsx(book -> {
            Sheet main = book.createSheet("供应商");
            put(main, 0, "编码", "名称");
            put(main, 1, "S01", "甲厂");
        });
        try (ImportSource source = ImportSource.preview(xlsx(onlyMain), ImportPreviewOptions.AUTO);
             ExcelBook book = source.book("供应商", "银行账户")) {
            ImportPreview preview = source.runPreview(() -> {
                book.sheet(schema());
                book.sheet(bankSchema());
                book.throwIfInvalid();
                return null;
            });
            assertThat(preview.errors()).singleElement().satisfies(e -> {
                assertThat(e.sheet()).isEqualTo("银行账户");
                assertThat(e.row()).isZero();
            });
        }

        ImportPreviewOptions pick = ImportPreviewOptions.parse("""
                {"sheets": {"银行账户": {"sourceSheet": "供应商"}, "供应商": {"sourceSheet": "账户"}}}""");
        try (ImportSource source = ImportSource.preview(xlsx(file), pick); ExcelBook book = source.book("供应商", "银行账户")) {
            ImportPreview preview = source.runPreview(() -> {
                book.sheet(schema());
                book.sheet(bankSchema());
                book.throwIfInvalid();
                return null;
            });
            assertThat(preview.sheets()).extracting(ImportPreviewSheet::sourceSheet).containsExactly("账户", "供应商");
        }
    }

    /** 规则：一张表超过 5000 行整个不收（1000，不是逐行 1003） */
    @Test
    void over5000Rows_rejected() throws IOException {
        byte[] file = xlsx(book -> {
            Sheet sheet = book.createSheet("数据");
            put(sheet, 0, "编码", "名称");
            for (int i = 1; i <= Excel.MAX_IMPORT_ROWS + 1; i++) {
                put(sheet, i, "S" + i, "厂" + i);
            }
        });

        try (ImportSource source = ImportSource.file(xlsx(file))) {
            assertThatThrownBy(() -> source.read(schema()))
                    .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(1000))
                    .hasMessageContaining("超过 5000 行");
        }
    }

    /** 规则：.xls（老格式）也收，认法一样 */
    @Test
    void xls_readable() throws IOException {
        byte[] file;
        try (HSSFWorkbook book = new HSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = book.createSheet("供应商列表");
            put(sheet, 0, "供应商资料");
            put(sheet, 1, "编码", "厂商", "金额");
            put(sheet, 2, "S01", "甲厂", 8);
            book.write(out);
            file = out.toByteArray();
        }

        try (ImportSource source = ImportSource.file(new MockMultipartFile("file", "供应商.xls", "application/vnd.ms-excel", file))) {
            assertThat(source.read(schema()).dataOrThrow()).singleElement().satisfies(row -> {
                assertThat(row.getName()).isEqualTo("甲厂");
                assertThat(row.getAmount()).isEqualByComparingTo("8");
            });
        }
    }

    // ---------- 造文件 ----------

    private static byte[] xlsx(Consumer<Workbook> build) throws IOException {
        try (XSSFWorkbook book = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            build.accept(book);
            book.write(out);
            return out.toByteArray();
        }
    }

    private static MockMultipartFile xlsx(byte[] bytes) {
        return new MockMultipartFile("file", "导入.xlsx", Excel.CONTENT_TYPE, bytes);
    }

    /** 往第 index 行写一排格子：数字写成数字格，null 不建格子 */
    private static void put(Sheet sheet, int index, Object... values) {
        Row row = sheet.getRow(index) != null ? sheet.getRow(index) : sheet.createRow(index);
        for (int i = 0; i < values.length; i++) {
            Object v = values[i];
            if (v instanceof Number n) {
                row.createCell(i).setCellValue(n.doubleValue());
            } else if (v != null) {
                Cell cell = row.createCell(i);
                cell.setCellValue(v.toString());
            }
        }
    }
}
