package com.lingmao.scm.common.excel;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.idempotency.RequestFingerprint;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 导入的来源（RFC 034）：传上来的 Excel 文件（.xls、.xlsx，先认表），或者页面上改好发回来的表（ImportTableForm）。
 * 10 处导入的"解析"那一步都从这里拿表，后面的检查、写入不管表是从哪来的：
 * <pre>
 * // 一张表的导入
 * ExcelImport&lt;SizeGroupRow&gt; sheet = source.read(schema());
 * // 几张表的导入（物料、供应商），按这个导入里的表名拿
 * try (ExcelBook book = source.book()) {
 *     ExcelImport&lt;SupplierExcelRow&gt; main = book.sheet(schema());
 *     ExcelImport&lt;SupplierBankExcelRow&gt; banks = book.optionalSheet(bankSchema());
 *     ...
 *     book.throwIfInvalid();
 * }
 * </pre>
 * Controller 造来源：老调法 multipart 传文件用 file(file)，JSON 用 table(form)，预览用 preview(file, options)；
 * Service 把它交给 FileImportService（execute 导入、preview 预览）。
 * <p>
 * 预览（preview）：认表、跑这个导入的解析和全部检查（含库里查重），走到 dataOrThrow / throwIfInvalid 就停，
 * 不写库、不做写库前的准备（存图片），把认出来的表、几句说明、问题清单一起返回（runPreview）。
 */
public final class ImportSource implements AutoCloseable {

    /** 预览最多标出多少处问题：全错的 5000 行能有几万处，页面上标不过来 */
    static final int MAX_PREVIEW_ERRORS = 1000;
    /** JSON 表最多几张 */
    private static final int MAX_TABLE_SHEETS = 10;

    private final MultipartFile file;
    private final ImportPreviewOptions options;
    private final ImportTableForm form;
    private final boolean preview;

    /** 几张表的导入：读的时候一直开着（图片从这里取），close 时关 */
    private Workbook workbook;
    /** 已经认给某张表的页 */
    private final Set<String> claimed = new HashSet<>();
    /** 几张表的导入里各张表的名字（book(names)）：文件里叫这些名字的页只按名字认给那张表，别的表按列挑的时候不碰 */
    private final Set<String> reserved = new HashSet<>();
    /** 读过的表，按读的顺序：预览照这个顺序列 */
    private final List<Recorded> recorded = new ArrayList<>();
    /** 导入自己加的预览提示（note），排在认表的提示后面 */
    private final List<ImportPreview.Note> extraNotes = new ArrayList<>();

    private record Recorded(String name, ExcelSchema<?> schema, boolean optional, ExcelTables.Recognized recognized,
                            List<String> otherSheets) {
    }

    private ImportSource(MultipartFile file, ImportPreviewOptions options, ImportTableForm form, boolean preview) {
        this.file = file;
        this.options = options == null ? ImportPreviewOptions.AUTO : options;
        this.form = form;
        this.preview = preview;
    }

    /** 老调法：multipart 传文件，照 RFC 034 的规则认表再导 */
    public static ImportSource file(MultipartFile file) {
        return new ImportSource(requireFile(file), ImportPreviewOptions.AUTO, null, false);
    }

    /** 预览：认表、只查不写。options 是页面上指定的页和列（不给 = 全自动） */
    public static ImportSource preview(MultipartFile file, ImportPreviewOptions options) {
        return new ImportSource(requireFile(file), options, null, true);
    }

    /**
     * 页面上改好的表。这里先查表本身：每张表最多 5000 行（超了 1000），行号从 1 起、一张表里不重复，表名不重复。
     * 格子的键是不是这个导入的字段，读的时候按列定义查
     */
    public static ImportSource table(ImportTableForm form) {
        if (form == null || form.sheets().isEmpty()) {
            throw new BizException("表是空的：没有要导入的行");
        }
        if (form.sheets().size() > MAX_TABLE_SHEETS) {
            throw new BizException("一次最多导 " + MAX_TABLE_SHEETS + " 张表");
        }
        Set<String> names = new HashSet<>();
        for (ImportTableForm.Sheet sheet : form.sheets()) {
            if (sheet == null) {
                throw new BizException("表里有一张是空的");
            }
            if (!names.add(sheet.name() == null ? "" : sheet.name())) {
                throw new BizException("「" + Objects.toString(sheet.name(), "") + "」这张表出现了两次");
            }
            if (sheet.rows().size() > Excel.MAX_IMPORT_ROWS) {
                throw ExcelTables.tooManyRows(sheet.name());
            }
            Set<Integer> rows = new HashSet<>();
            for (ImportPreviewRow row : sheet.rows()) {
                if (row == null || row.row() < 1) {
                    throw new BizException("表里的行号要从 1 起（照预览带回来的行号）");
                }
                if (!rows.add(row.row())) {
                    throw new BizException(where(sheet.name()) + "第 " + row.row() + " 行出现了两次");
                }
            }
        }
        return new ImportSource(null, ImportPreviewOptions.AUTO, form, false);
    }

    private static MultipartFile requireFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BizException("文件不能为空");
        }
        return file;
    }

    /** 预览：只认、只查，不写库 */
    public boolean isPreview() {
        return preview;
    }

    /** 页面发回来的表单字段（账号导入的初始密码）；传文件的、没有这个字段的是 null */
    public String field(String name) {
        return form == null ? null : form.fields().get(name);
    }

    // ---------- 读表 ----------

    /**
     * 一张表的导入：文件里在所有页里挑表头对上最多的一页认（options 指定了页就用那一页），JSON 拿那张没有名字的表。
     * 一行数据都没有（没认出表头、表头下面是空的）算一处问题（行号 0），dataOrThrow 时和别的问题一起报
     */
    public <R> ExcelImport<R> read(ExcelSchema<R> schema) {
        if (form != null) {
            ImportTableForm.Sheet sheet = form.sheets().stream().filter(s -> s.name() == null || s.name().isEmpty())
                    .findFirst().orElse(form.sheets().size() == 1 ? form.sheets().getFirst() : null);
            ExcelImport<R> data = ExcelReader.readTable(schema, sheet == null ? List.of() : tableRows(sheet, schema, null), null, false);
            if (data.lines().isEmpty()) {
                data.addError(new ImportError(null, 0, null, "表里没有数据"));
            }
            return data;
        }
        try (Workbook book = open()) {
            List<Sheet> sheets = ExcelTables.dataSheets(book);
            ImportPreviewOptions.SheetOption option = options.sheet(null);
            Sheet sheet = chosen(book, option);
            if (sheet == null) {
                sheet = ExcelTables.bestSheet(sheets, schema, List.of(Excel.DATA_SHEET, schema.name()), false);
            }
            if (sheet == null) {
                // 一页都认不出：给页面看"数据"页或者第一页，让人换
                sheet = book.getSheet(Excel.DATA_SHEET) != null ? book.getSheet(Excel.DATA_SHEET) : sheets.isEmpty() ? null : sheets.getFirst();
            }
            ExcelTables.Recognized recognized = sheet == null ? ExcelTables.Recognized.none(null)
                    : ExcelTables.recognize(sheet, schema, option == null ? null : option.mapping(), null);
            ExcelImport<R> data = ExcelReader.readTable(schema, recognized.rows(), null, preview);
            if (data.lines().isEmpty()) {
                data.addError(new ImportError(null, 0, null, noData(null, sheet, recognized)));
            }
            recorded.add(new Recorded(null, schema, false, recognized, others(sheets, sheet)));
            return data;
        } catch (IOException e) {
            throw new UncheckedIOException("关闭导入文件失败", e);
        }
    }

    /**
     * 几张表的导入，按这个导入里的表名读，见 ExcelBook。用 try-with-resources 关掉。
     * sheetNames 是这个导入全部表的名字（含可有可无的）：文件里叫这些名字的页只按名字认，
     * 比如没有"物料信息多单位"时，不会把"物料信息多供应商多单位"按列认成它
     */
    public ExcelBook book(String... sheetNames) {
        for (String name : sheetNames) {
            reserved.add(ExcelReader.normalizeHeader(name));
        }
        return new ExcelBook(this);
    }

    /** 预览时导入自己要说的话（比如物料文件里的图片改过表再导就不带了），排在认表的提示后面；不是预览的不记 */
    public void note(ImportPreview.Note note) {
        if (preview) {
            extraNotes.add(note);
        }
    }

    /**
     * 几张表的导入里的一张。文件：先按页名对（options 指定了页就用那一页），对不上在还没认给别的表的页里挑表头对上最多的；
     * JSON：拿同名的表。必须有的表没找到、没认出表头，算一处问题（行号 0）
     */
    <R> ExcelImport<R> readSheet(ExcelSchema<R> schema, boolean required) {
        String name = schema.name();
        if (form != null) {
            ImportTableForm.Sheet sheet = form.sheets().stream().filter(s -> name.equals(s.name())).findFirst().orElse(null);
            ExcelImport<R> data = ExcelReader.readTable(schema, sheet == null ? List.of() : tableRows(sheet, schema, name), name, false);
            if (sheet == null && required) {
                data.addError(new ImportError(name, 0, null, "表里没有「" + name + "」这张表"));
            }
            return data;
        }
        Workbook book = workbook();
        List<Sheet> sheets = ExcelTables.dataSheets(book);
        ImportPreviewOptions.SheetOption option = options.sheet(name);
        Sheet sheet = chosen(book, option);
        if (sheet == null) {
            sheet = byName(book, name);
        }
        if (sheet == null) {
            // 按列挑：别的表的页（按名字）不碰；可有可无的表要求严一点：至少对上 2 列、而且必填的全对上
            sheet = ExcelTables.bestSheet(sheets.stream().filter(s -> !claimed.contains(s.getSheetName())
                    && !reserved.contains(ExcelReader.normalizeHeader(s.getSheetName()))).toList(), schema, List.of(name), !required);
        }
        ExcelTables.Recognized recognized = sheet == null ? ExcelTables.Recognized.none(null)
                : ExcelTables.recognize(sheet, schema, option == null ? null : option.mapping(), name);
        if (sheet != null) {
            claimed.add(sheet.getSheetName());
        }
        ExcelImport<R> data = ExcelReader.readTable(schema, recognized.rows(), name, preview);
        // 必须有的表没找到、没认出表头；可有可无的表按名字找到了、有字却认不出表头（不能悄悄丢掉）
        if (required ? sheet == null || !recognized.found() : sheet != null && !recognized.found() && !ExcelTables.isBlank(sheet)) {
            data.addError(new ImportError(name, 0, null, noData(name, sheet, recognized)));
        }
        recorded.add(new Recorded(name, schema, !required, recognized, others(sheets, sheet)));
        return data;
    }

    /** 认给 schemaName 那张表的页、表头的行下标；没认出来是 null（图片按它找） */
    record Located(Sheet sheet, int headerIndex) {
    }

    Located located(String schemaName) {
        if (workbook == null) {
            return null;
        }
        for (Recorded r : recorded) {
            if (schemaName.equals(r.name()) && r.recognized().found()) {
                Sheet sheet = workbook.getSheet(r.recognized().sourceSheet());
                return sheet == null ? null : new Located(sheet, r.recognized().headerIndex());
            }
        }
        return null;
    }

    /** options 指定的页；指定的页文件里没有，1000 */
    private static Sheet chosen(Workbook book, ImportPreviewOptions.SheetOption option) {
        if (option == null || option.sourceSheet() == null || option.sourceSheet().isEmpty()) {
            return null;
        }
        Sheet sheet = book.getSheet(option.sourceSheet());
        if (sheet == null) {
            throw new BizException("文件里没有「" + option.sourceSheet() + "」这一页");
        }
        return sheet;
    }

    /** 页名和表名一样的页（空白、全角半角不算）；已经认给别的表的不算 */
    private Sheet byName(Workbook book, String name) {
        Sheet exact = book.getSheet(name);
        if (exact != null && !claimed.contains(exact.getSheetName())) {
            return exact;
        }
        String key = ExcelReader.normalizeHeader(name);
        for (int i = 0; i < book.getNumberOfSheets(); i++) {
            Sheet sheet = book.getSheetAt(i);
            if (!claimed.contains(sheet.getSheetName()) && ExcelReader.normalizeHeader(sheet.getSheetName()).equals(key)) {
                return sheet;
            }
        }
        return null;
    }

    private static List<String> others(List<Sheet> sheets, Sheet chosen) {
        return sheets.stream().map(Sheet::getSheetName)
                .filter(name -> chosen == null || !name.equals(chosen.getSheetName())).toList();
    }

    private static String noData(String name, Sheet sheet, ExcelTables.Recognized recognized) {
        if (sheet == null) {
            return name == null ? "文件里没有能读的工作表" : "文件里没找到「" + name + "」这张表：在预览里换一页试试，或者照模板改页名";
        }
        if (!recognized.found()) {
            return "「" + sheet.getSheetName() + "」这一页没认出表头：前 " + ExcelTables.HEADER_ROWS
                    + " 行里没有一行对得上两列。换一页，或者下载模板照着填";
        }
        return "表头下面没有数据：表头是第 " + recognized.headerRow() + " 行，从下一行起一行填一条";
    }

    /** JSON 表的行：格子的键要是这个导入的字段（页面照预览的 fields 发），空格子去掉，全空的行跳过 */
    private static List<ImportPreviewRow> tableRows(ImportTableForm.Sheet sheet, ExcelSchema<?> schema, String name) {
        Set<String> fields = schema.importColumns().stream().map(ExcelColumn::header).collect(Collectors.toSet());
        List<ImportPreviewRow> rows = new ArrayList<>();
        for (ImportPreviewRow row : sheet.rows()) {
            Map<String, String> cells = new LinkedHashMap<>();
            row.cells().forEach((field, value) -> {
                if (!fields.contains(field)) {
                    throw new BizException(where(name) + "「" + field + "」不是这个导入的字段");
                }
                String text = value == null ? "" : ExcelReader.clean(value);
                if (!text.isEmpty()) {
                    cells.put(field, text);
                }
            });
            if (!cells.isEmpty()) {
                rows.add(new ImportPreviewRow(row.row(), cells));
            }
        }
        return rows;
    }

    private static String where(String name) {
        return name == null || name.isEmpty() ? "表里" : "「" + name + "」这张表里";
    }

    private Workbook workbook() {
        if (workbook == null) {
            workbook = open();
        }
        return workbook;
    }

    /** .xls、.xlsx 都收，按文件头认；10MB、压缩炸弹、带宏、带密码的说清原因（1000） */
    private Workbook open() {
        try (InputStream in = file.getInputStream()) {
            return ExcelReader.openAny(in);
        } catch (IOException e) {
            throw new BizException("读取上传的文件失败，请重新选择文件");
        }
    }

    @Override
    public void close() {
        if (workbook != null) {
            try {
                workbook.close();
            } catch (IOException e) {
                throw new UncheckedIOException("关闭导入文件失败", e);
            } finally {
                workbook = null;
            }
        }
    }

    // ---------- 幂等 ----------

    /**
     * 幂等的指纹（FileImportService）：文件是文件内容的 SHA-256；JSON 表是规整后的表的 SHA-256
     * （空格子去掉、首尾空白去掉、键排好；表单字段 fields 不算：账号导入的初始密码不进库）。文件超过 10MB 回 413
     */
    public String fingerprint(JsonMapper json) {
        if (form != null) {
            List<Map<String, Object>> sheets = new ArrayList<>();
            for (ImportTableForm.Sheet sheet : form.sheets()) {
                List<Map<String, Object>> rows = new ArrayList<>();
                for (ImportPreviewRow row : sheet.rows()) {
                    Map<String, String> cells = new TreeMap<>();
                    row.cells().forEach((field, value) -> {
                        String text = value == null ? "" : ExcelReader.clean(value);
                        if (!text.isEmpty()) {
                            cells.put(field, text);
                        }
                    });
                    rows.add(Map.of("row", row.row(), "cells", cells));
                }
                sheets.add(Map.of("name", Objects.toString(sheet.name(), ""), "rows", rows));
            }
            return RequestFingerprint.of(json, Map.of("table", sheets));
        }
        if (file.getSize() > Excel.MAX_IMPORT_BYTES) {
            throw new BizException(413, "文件超过 10MB，请分批导入");
        }
        try (InputStream input = file.getInputStream()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[16 * 1024];
            long size = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                if ((size += count) > Excel.MAX_IMPORT_BYTES) {
                    throw new BizException(413, "文件超过 10MB，请分批导入");
                }
                digest.update(buffer, 0, count);
            }
            if (size == 0) {
                throw new BizException("文件不能为空");
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        } catch (IOException failure) {
            throw new BizException("读取文件失败，请重新选择文件");
        }
    }

    // ---------- 预览 ----------

    /**
     * 跑一遍这个导入的解析（parse 就是导入时 FileImportService.execute 的那个），在检查的终点停下，
     * 返回认出来的表、几句说明和全部问题。parse 里抛的 1003 也收进问题清单；别的错照常抛（文件打不开、超 5000 行是 1000）
     */
    public ImportPreview runPreview(Supplier<?> parse) {
        if (!preview) {
            throw new IllegalStateException("not a preview source");
        }
        List<ImportError> errors;
        try {
            parse.get();
            errors = List.of();
        } catch (ImportPreviewStop stop) {
            errors = stop.errors();
        } catch (BizException e) {
            if (e.getCode() != ErrorCodes.IMPORT_INVALID || !(e.getData() instanceof List<?> list)) {
                throw e;
            }
            errors = list.stream().map(ImportError.class::cast).toList();
        } finally {
            close();
        }
        return previewOf(errors);
    }

    private ImportPreview previewOf(List<ImportError> errors) {
        List<ImportPreviewSheet> sheets = new ArrayList<>();
        List<ImportPreview.Note> notes = new ArrayList<>();
        boolean several = recorded.stream().anyMatch(r -> r.name() != null);
        for (Recorded r : recorded) {
            ExcelTables.Recognized recognized = r.recognized();
            List<ImportField> fields = r.schema().importColumns().stream().map(ImportField::of).toList();
            sheets.add(new ImportPreviewSheet(r.name(), recognized.sourceSheet(), r.otherSheets(), recognized.headerRow(),
                    r.optional(), fields, recognized.columns(), recognized.rows(), recognized.skipped()));
            describe(r, several, notes);
        }
        notes.addAll(extraNotes);
        long badRows = errors.stream().filter(e -> e.row() > 0).map(e -> e.sheet() + ":" + e.row()).distinct().count();
        if (errors.isEmpty()) {
            notes.add(ImportPreview.Note.ok("照导入的规则查过了，没有问题，能导入"));
        } else {
            notes.add(ImportPreview.Note.warn("有 " + errors.size() + " 处问题" + (badRows > 0 ? "，在 " + badRows + " 行里" : "")
                    + "：改好才能导入，一行都不会先导"));
        }
        if (errors.size() > MAX_PREVIEW_ERRORS) {
            notes.add(ImportPreview.Note.warn("问题太多，只标出了前 " + MAX_PREVIEW_ERRORS + " 处：多半是列对错了，先看看上面的列"));
            errors = errors.subList(0, MAX_PREVIEW_ERRORS);
        }
        return new ImportPreview(List.copyOf(sheets), List.copyOf(notes), List.copyOf(errors));
    }

    /** 一张表认得怎么样，口气照工艺单的认表（CraftImporter） */
    private static void describe(Recorded r, boolean several, List<ImportPreview.Note> notes) {
        ExcelTables.Recognized recognized = r.recognized();
        String label = several ? "「" + r.name() + "」" : "";
        String source = recognized.sourceSheet();
        if (source == null) {
            if (r.optional()) {
                notes.add(ImportPreview.Note.info("文件里没有" + label + "这张表，可以没有"));
            } else {
                notes.add(ImportPreview.Note.warn(several ? "文件里没找到" + label + "这张表：在上面换一页试试" : "文件里没有能读的工作表"));
            }
            return;
        }
        String where = !several ? "认的是「" + source + "」这一页"
                : r.name().equals(source) ? label + "在「" + source + "」这一页"
                : label + "认的是文件里的「" + source + "」这一页";
        if (!recognized.found()) {
            notes.add(ImportPreview.Note.warn(where + "，没认出表头：前 " + ExcelTables.HEADER_ROWS
                    + " 行里没有一行对得上两列。换一页，或者下载模板照着填"));
            return;
        }
        notes.add(ImportPreview.Note.ok(where + "，第 " + recognized.headerRow() + " 行是表头" + (recognized.grouped() ? "（两行表头）" : "")));
        // 没对上字段的列：领猫导出里有、我们认识但不导的（ExcelSchema.ignore，比如物料的"图片"另外处理）单列，不算"没用上"
        List<String> unused = new ArrayList<>();
        List<String> skippedKnown = new ArrayList<>();
        for (ImportSourceColumn c : recognized.columns()) {
            if (c.field() != null || c.header().isEmpty()) {
                continue;
            }
            int cut = c.header().lastIndexOf(" / ");                          // 两行表头显示成"上面 / 下面"
            String own = cut < 0 ? c.header() : c.header().substring(cut + 3);
            (r.schema().isIgnored(ExcelReader.normalizeHeader(own)) ? skippedKnown : unused).add(c.header());
        }
        String matched = label + "对上 " + recognized.columnOfField().size() + " 列"
                + (skippedKnown.isEmpty() ? "" : "；认识、不导的列：" + list(skippedKnown, 20));
        notes.add(unused.isEmpty() ? ImportPreview.Note.ok(matched)
                : ImportPreview.Note.info(matched + "；没用上的列：" + list(unused, 20)));
        List<String> missing = r.schema().importColumns().stream()
                .filter(c -> c.isRequired() && !recognized.columnOfField().containsKey(c.header())).map(ExcelColumn::header).toList();
        if (!missing.isEmpty()) {
            notes.add(ImportPreview.Note.warn(label + "缺必填的列：" + String.join("、", missing)
                    + "。点表头从文件里挑一列，或者在格子里填"));
        }
        if (!recognized.skipped().isEmpty()) {
            Set<String> words = new LinkedHashSet<>();
            recognized.skipped().forEach(s -> words.add(s.text().length() > 10 ? s.text().substring(0, 10) + "…" : s.text()));
            List<String> rows = recognized.skipped().stream().map(s -> String.valueOf(s.row())).toList();
            notes.add(ImportPreview.Note.info(label + "跳过第 " + list(rows, 10) + " 行（" + String.join("、", words) + "）"));
        }
        notes.add(ImportPreview.Note.info(label + "一共 " + recognized.rows().size() + " 行"));
    }

    private static String list(List<String> items, int limit) {
        String listed = items.stream().limit(limit).collect(Collectors.joining("、"));
        return items.size() > limit ? listed + " 等 " + items.size() + " 个" : listed;
    }

    /** 测试用：认出来的各表的字段 → 第几列 */
    Map<String, Map<String, Integer>> mappings() {
        Map<String, Map<String, Integer>> result = new HashMap<>();
        recorded.forEach(r -> result.put(Objects.toString(r.name(), ""), r.recognized().columnOfField()));
        return result;
    }
}
