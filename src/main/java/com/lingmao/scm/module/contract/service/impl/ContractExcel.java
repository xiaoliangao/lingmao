package com.lingmao.scm.module.contract.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.contract.entity.ContractFill;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormat;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 合同模板的 Excel（RFC 020 §2）：读出模板里的占位符；按填好的值生成一份新的 Excel。
 * 只看单元格里的字：页眉页脚、文本框、批注里的不管
 */
final class ContractExcel {

    static final Pattern PH = Pattern.compile("\\{\\{\\s*([^{}]*?)\\s*}}");
    private static final String MONEY_FORMAT = "#,##0.00";

    /** 模板里的占位符：按出现的顺序，去重；detailCount = {{明细}} 出现了几次 */
    record Scan(List<String> names, int detailCount) {
    }

    private ContractExcel() {
    }

    static Scan scan(byte[] xlsx) {
        try (Workbook wb = open(xlsx)) {
            Set<String> names = new LinkedHashSet<>();
            int details = 0;
            for (Sheet sheet : wb) {
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        if (cell.getCellType() != CellType.STRING) {
                            continue;
                        }
                        Matcher m = PH.matcher(cell.getStringCellValue());
                        while (m.find()) {
                            names.add(m.group(1));
                            if (ContractPlaceholders.DETAIL.equals(m.group(1))) {
                                details++;
                            }
                        }
                    }
                }
            }
            return new Scan(List.copyOf(names), details);
        } catch (IOException e) {
            throw new BizException("读不了这个 Excel，请另存为 .xlsx 再传");
        }
    }

    /** 用模板生成合同：先在 {{明细}} 那里展开明细表（下面的行往下挪），再把别的占位符换成值 */
    static byte[] render(byte[] template, ContractFill fill) {
        try (Workbook wb = open(template); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Styles styles = new Styles(wb);
            for (Sheet sheet : wb) {
                Cell detail = findDetail(sheet);
                if (detail != null && fill.detail() != null) {
                    writeTable(sheet, detail, fill.detail(), styles);
                }
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        if (cell.getCellType() == CellType.STRING) {
                            fillCell(cell, fill.values(), styles);
                        }
                    }
                }
            }
            wb.setForceFormulaRecalculation(true);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("生成合同 Excel 失败", e);
        }
    }

    private static Workbook open(byte[] xlsx) throws IOException {
        try {
            return new XSSFWorkbook(new ByteArrayInputStream(xlsx));
        } catch (RuntimeException e) {             // 不是 xlsx（xls、改了扩展名的）POI 抛的是各种运行时异常
            throw new IOException(e);
        }
    }

    private static Cell findDetail(Sheet sheet) {
        for (Row row : sheet) {
            for (Cell cell : row) {
                if (cell.getCellType() == CellType.STRING) {
                    Matcher m = PH.matcher(cell.getStringCellValue());
                    while (m.find()) {
                        if (ContractPlaceholders.DETAIL.equals(m.group(1))) {
                            return cell;
                        }
                    }
                }
            }
        }
        return null;
    }

    /** 明细表从 {{明细}} 那一格起：第一行表头，中间每行一条，最后一行合计；占位符那一行当表头，下面插 (行数 + 1) 行 */
    private static void writeTable(Sheet sheet, Cell anchor, ContractFill.Table table, Styles styles) {
        int top = anchor.getRowIndex();
        int left = anchor.getColumnIndex();
        int extra = table.rows().size() + 1;
        if (top + 1 <= sheet.getLastRowNum()) {
            sheet.shiftRows(top + 1, sheet.getLastRowNum(), extra, true, false);
        }
        CellStyle base = anchor.getCellStyle();
        writeRow(sheet, top, left, table.headers(), null, styles.header(base));
        for (int i = 0; i < table.rows().size(); i++) {
            writeRow(sheet, top + 1 + i, left, table.rows().get(i), table.formats(), styles.body(base));
        }
        writeRow(sheet, top + extra, left, table.total(), table.formats(), styles.total(base));
    }

    private static void writeRow(Sheet sheet, int r, int left, List<String> values, List<String> formats, Map<String, CellStyle> style) {
        Row row = sheet.getRow(r) != null ? sheet.getRow(r) : sheet.createRow(r);
        for (int i = 0; i < values.size(); i++) {
            Cell cell = row.getCell(left + i) != null ? row.getCell(left + i) : row.createCell(left + i);
            String v = values.get(i) == null ? "" : values.get(i);
            String format = formats == null ? null : formats.get(i);
            BigDecimal n = format == null ? null : number(v);
            if (n != null) {
                cell.setCellValue(n.doubleValue());
                cell.setCellStyle(style.get(fit(format, n)));
            } else {
                cell.setCellValue(v);
                cell.setCellStyle(style.get(null));
            }
        }
    }

    /**
     * 可选小数位（#）按这一格的值收成固定位数：Excel、WPS 显示 #,##0.### 的整数会带个小数点（"100."），
     * 发给供应商的合同上不好看（12-04 测试服务器上发现）。100 → #,##0，1101.6 → #,##0.0；0 的位数照旧保底
     */
    static String fit(String format, BigDecimal n) {
        int dot = format.indexOf('.');
        if (dot < 0 || format.indexOf('#', dot) < 0) return format;
        String frac = format.substring(dot + 1);
        int min = (int) frac.chars().filter(c -> c == '0').count();
        int max = min + (int) frac.chars().filter(c -> c == '#').count();
        int places = Math.min(max, Math.max(min, Math.max(0, n.stripTrailingZeros().scale())));
        return places == 0 ? format.substring(0, dot) : format.substring(0, dot + 1) + "0".repeat(places);
    }

    /** 一格里只有一个数字占位符的填成数字；别的把占位符换成文字 */
    private static void fillCell(Cell cell, Map<String, String> values, Styles styles) {
        String text = cell.getStringCellValue();
        Matcher whole = PH.matcher(text.strip());
        if (whole.matches() && ContractPlaceholders.numeric(whole.group(1))) {
            BigDecimal n = number(values.getOrDefault(whole.group(1), ""));
            if (n != null) {
                cell.setCellValue(n.doubleValue());
                cell.setCellStyle(styles.money(cell.getCellStyle()));
                return;
            }
        }
        Matcher m = PH.matcher(text);
        if (!m.find()) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        m.reset();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(values.getOrDefault(m.group(1), "")));
        }
        m.appendTail(sb);
        cell.setCellValue(sb.toString());
    }

    /** 读成页面上画的表格数据（ExcelPreview，和资料包工艺单预览一样） */
    static com.lingmao.scm.common.excel.ExcelPreview.Book preview(java.nio.file.Path path) {
        try (java.io.InputStream in = java.nio.file.Files.newInputStream(path); Workbook wb = new XSSFWorkbook(in)) {
            return com.lingmao.scm.common.excel.ExcelPreview.of(wb);
        } catch (IOException e) {
            throw new BizException("这个 Excel 读不了，请下载看");
        }
    }

    /** "12,345.60" → 12345.60；不是数字（空的、带单位的）返回 null */
    static BigDecimal number(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(s.replace(",", "").strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 样式要复用：Excel 一个文件最多 64000 种样式，每格新建一个会超 */
    private static final class Styles {
        private final Workbook wb;
        private final DataFormat dataFormat;
        private final Map<String, CellStyle> cache = new HashMap<>();
        private final Map<Short, Map<String, CellStyle>> headers = new HashMap<>();
        private final Map<Short, Map<String, CellStyle>> bodies = new HashMap<>();
        private final Map<Short, Map<String, CellStyle>> totals = new HashMap<>();

        Styles(Workbook wb) {
            this.wb = wb;
            this.dataFormat = wb.createDataFormat();
        }

        /** 整格数字：格子原来设了数字格式的照用，没设（常规）的按 #,##0.00 */
        CellStyle money(CellStyle base) {
            if (base.getDataFormat() != 0) {
                return base;
            }
            return cache.computeIfAbsent("money-" + base.getIndex(), k -> {
                CellStyle s = wb.createCellStyle();
                s.cloneStyleFrom(base);
                s.setDataFormat(dataFormat.getFormat(MONEY_FORMAT));
                return s;
            });
        }

        Map<String, CellStyle> header(CellStyle base) {
            return headers.computeIfAbsent(base.getIndex(), k -> variants(base, true, HorizontalAlignment.CENTER));
        }

        Map<String, CellStyle> body(CellStyle base) {
            return bodies.computeIfAbsent(base.getIndex(), k -> variants(base, false, null));
        }

        Map<String, CellStyle> total(CellStyle base) {
            return totals.computeIfAbsent(base.getIndex(), k -> variants(base, true, null));
        }

        /** 文字一种（键 null）、每种数字格式一种；都加细框 */
        private Map<String, CellStyle> variants(CellStyle base, boolean bold, HorizontalAlignment align) {
            Map<String, CellStyle> map = new LazyMap(format -> {
                CellStyle s = wb.createCellStyle();
                s.cloneStyleFrom(base);
                s.setBorderTop(BorderStyle.THIN);
                s.setBorderBottom(BorderStyle.THIN);
                s.setBorderLeft(BorderStyle.THIN);
                s.setBorderRight(BorderStyle.THIN);
                s.setWrapText(false);
                if (bold) {
                    Font f = wb.createFont();
                    Font old = wb.getFontAt(base.getFontIndex());
                    f.setFontName(old.getFontName());
                    f.setFontHeightInPoints(old.getFontHeightInPoints());
                    f.setBold(true);
                    s.setFont(f);
                }
                if (align != null) {
                    s.setAlignment(align);
                } else if (format != null) {
                    s.setAlignment(HorizontalAlignment.RIGHT);
                    s.setDataFormat(dataFormat.getFormat(format));
                }
                return s;
            });
            return map;
        }
    }

    /** get 不到就现建（HashMap.computeIfAbsent 不收 null 键，文字样式的键是 null） */
    private static final class LazyMap extends HashMap<String, CellStyle> {
        private final java.util.function.Function<String, CellStyle> maker;
        private CellStyle text;

        LazyMap(java.util.function.Function<String, CellStyle> maker) {
            this.maker = maker;
        }

        @Override
        public CellStyle get(Object key) {
            if (key == null) {
                if (text == null) {
                    text = maker.apply(null);
                }
                return text;
            }
            return super.computeIfAbsent((String) key, maker);
        }
    }

    /** 测试用：把一份 Excel 第一张表读成文字（行 → 列），数字格读成数字的字面 */
    static List<List<String>> dump(byte[] xlsx) {
        try (Workbook wb = open(xlsx)) {
            List<List<String>> out = new ArrayList<>();
            Sheet sheet = wb.getSheetAt(0);
            for (int r = 0; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                List<String> cells = new ArrayList<>();
                if (row != null) {
                    for (int c = 0; c < row.getLastCellNum(); c++) {
                        Cell cell = row.getCell(c);
                        cells.add(cell == null ? "" : switch (cell.getCellType()) {
                            case NUMERIC -> BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros().toPlainString();
                            case STRING -> cell.getStringCellValue();
                            default -> "";
                        });
                    }
                }
                out.add(cells);
            }
            return out;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
