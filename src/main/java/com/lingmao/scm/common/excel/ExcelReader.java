package com.lingmao.scm.common.excel;

import com.lingmao.scm.common.exception.BizException;
import org.apache.poi.EmptyFileException;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 读导入文件（RFC 001 §9.3）。对外的入口是 Excel.read（一张表）、Excel.open（按名字读几张表） */
final class ExcelReader {

    /**
     * .xlsx 是个 zip 包，里面每个文件解压后最大多少。5000 行几十列的表格，工作表的 XML 也就十来 MB；
     * 不限的话一个 10MB 的"压缩炸弹"能解出几 GB，整个应用内存撑爆（POI 默认上限是 4GB）。
     * 这是 POI 的全局设置，整个应用只有这里读 Excel
     */
    static {
        ZipSecureFile.setMaxEntrySize(ExcelArchiveGuard.MAX_ENTRY_BYTES);
        // 图片另算（ExcelArchiveGuard 分开数：别的条目 128 个，xl/media/ 下 5000 个）
        ZipSecureFile.setMaxFileCount(ExcelArchiveGuard.MAX_FILES + ExcelArchiveGuard.MAX_MEDIA_FILES);
    }

    private ExcelReader() {
    }

    /** 用 POI 打开之前，先检查真实的 OOXML 压缩包和它要占的内存上限。 */
    static Workbook open(InputStream in) {
        try {
            return WorkbookFactory.create(new ByteArrayInputStream(ExcelArchiveGuard.inspect(in)));
        } catch (BizException e) {
            throw e;
        } catch (EmptyFileException e) {
            throw new BizException("文件是空的");
        } catch (EncryptedDocumentException e) {
            throw new BizException("文件设了密码，请在 Excel 里去掉密码再导入");
        } catch (IOException | RuntimeException e) {
            throw new BizException("文件打不开，可能不是 Excel 文件或者已经损坏。请用 Excel 打开、另存为 .xlsx 再导入");
        }
    }

    /**
     * .xls、.xlsx 都收（资料包的工艺单预览、BOM 表导入，RFC 011）：按文件头认，不看扩展名。
     * .xlsx 照导入的规矩先查压缩包；.xls 查 OLE 目录（有没有工作簿、有没有宏、条目数），10MB 以内
     */
    static Workbook openAny(InputStream in) {
        try {
            byte[] bytes = in.readNBytes((int) Excel.MAX_IMPORT_BYTES + 1);
            if (bytes.length > Excel.MAX_IMPORT_BYTES) {
                throw new BizException("文件超过 " + Excel.MAX_IMPORT_BYTES / 1024 / 1024 + "MB");
            }
            if (ExcelArchiveGuard.isOle(bytes)) {
                ExcelArchiveGuard.inspectOle(bytes);
                return WorkbookFactory.create(new ByteArrayInputStream(bytes));
            }
            if (bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K') {
                throw new BizException("文件打不开：只收 .xls、.xlsx 的 Excel 文件");
            }
            return WorkbookFactory.create(new ByteArrayInputStream(ExcelArchiveGuard.inspect(new ByteArrayInputStream(bytes))));
        } catch (BizException e) {
            throw e;
        } catch (EmptyFileException e) {
            throw new BizException("文件是空的");
        } catch (EncryptedDocumentException e) {
            throw new BizException("文件设了密码，请在 Excel 里去掉密码再试");
        } catch (IOException | RuntimeException e) {
            throw new BizException("文件打不开，可能不是 Excel 文件或者已经损坏。请用 Excel 打开、另存一份再试");
        }
    }

    /** 只读一张表的导入读哪一张："数据"，没有就第一张（工作表改了名、或者数据贴进了新建的文件） */
    static Sheet dataSheet(Workbook workbook) {
        Sheet sheet = workbook.getSheet(Excel.DATA_SHEET);
        if (sheet == null && workbook.getNumberOfSheets() > 0) {
            sheet = workbook.getSheetAt(0);
        }
        if (sheet == null) {
            throw new BizException("文件里没有工作表");
        }
        return sheet;
    }

    /** 整张表是空的：一行都没有，或者第 1 行（表头）一个字都没有 */
    static boolean isBlank(Sheet sheet) {
        Row header = sheet.getRow(0);
        if (header == null) {
            return true;
        }
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        for (Cell cell : header) {
            if (!textOf(cell, formatter).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /**
     * 读一张表：先对表头，再逐行解析。表头没对上（缺必填列、不认识的列），行都不读，返回的结果 headerFailed：
     * 多半是改了名，数据会对错列或者悄悄丢掉，后面的行读了也没意义。
     * 超过 5000 行直接抛 1000，整个文件不收。
     *
     * @param sheetName 问题清单里写的工作表名；只读一张表的导入传 null，清单里不带表名
     */
    static <R> ExcelImport<R> read(ExcelSchema<R> schema, Sheet sheet, String sheetName) {
        // 数字按显示的文字读（不经过 double）。Locale 固定：不然小数点跟着服务器的语言设置走，德语环境下是逗号
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        List<ImportError> headerErrors = new ArrayList<>();
        Map<Integer, ExcelColumn<R, ?>> columns = readHeader(schema, sheet.getRow(0), formatter, sheetName, headerErrors);
        if (!headerErrors.isEmpty()) {
            return new ExcelImport<>(sheetName, List.of(), headerErrors, true, false);
        }

        List<ExcelImport.Line<R>> lines = new ArrayList<>();
        List<ImportError> errors = new ArrayList<>();
        for (int index = 1; index <= sheet.getLastRowNum(); index++) {
            Row row = sheet.getRow(index);
            if (row == null) {
                continue;
            }
            Map<Integer, String> texts = new HashMap<>();
            columns.keySet().forEach(col -> texts.put(col, textOf(row.getCell(col), formatter)));
            // 空行跳过：有的人在中间空几行分组，删了数据的行也常常还留着格式
            if (texts.values().stream().allMatch(String::isEmpty)) {
                continue;
            }
            if (lines.size() >= Excel.MAX_IMPORT_ROWS) {
                String where = sheetName == null ? "" : "「" + sheetName + "」这张表";
                throw new BizException(where + "超过 " + Excel.MAX_IMPORT_ROWS + " 行了，请拆成几个文件分批导入");
            }
            int rowNumber = index + 1;
            R data = schema.newRow();
            columns.forEach((col, column) -> {
                Cell cell = row.getCell(col);
                String problem = cell != null && cell.getCellType() == CellType.FORMULA
                        ? "不允许公式或公式前缀，请粘贴为值；纯文字请在前面加英文单引号"
                        : readCell(column, data, column.cellText(cell, formatter));
                if (problem != null) {
                    errors.add(new ImportError(sheetName, rowNumber, column.header(), problem));
                }
            });
            lines.add(new ExcelImport.Line<>(rowNumber, data));
        }
        return new ExcelImport<>(sheetName, lines, errors, false, false);
    }

    /**
     * 从一张字的表读进行对象（RFC 034）：文件认出来的表、页面上改好发回来的表都走这里，逐格解析、校验和文件一样。
     * rows 已经去掉了空行、合计行；超没超 5000 行在认表、收 JSON 时查过了
     *
     * @param sheetName 问题清单里写的工作表名；一张表的导入传 null
     * @param preview   预览：dataOrThrow 走到就停（见 ExcelImport），后面的写库准备不做
     */
    static <R> ExcelImport<R> readTable(ExcelSchema<R> schema, List<ImportPreviewRow> rows, String sheetName, boolean preview) {
        List<ExcelImport.Line<R>> lines = new ArrayList<>();
        List<ImportError> errors = new ArrayList<>();
        List<ExcelColumn<R, ?>> columns = schema.importColumns();
        for (ImportPreviewRow row : rows) {
            R data = schema.newRow();
            for (ExcelColumn<R, ?> column : columns) {
                String text = row.cells().get(column.header());
                String problem = readCell(column, data, text == null ? "" : clean(text));
                if (problem != null) {
                    errors.add(new ImportError(sheetName, row.row(), column.header(), problem));
                }
            }
            lines.add(new ExcelImport.Line<>(row.row(), data));
        }
        return new ExcelImport<>(sheetName, lines, errors, false, preview);
    }

    /**
     * 一格的字读进行对象：文字、选项列里手写的 = + - @ 开头的拦住（防公式注入，RFC 001）；
     * 我们导出时给这种字加的英文单引号，导回来时还原成原文
     */
    private static <R> String readCell(ExcelColumn<R, ?> column, R data, String text) {
        boolean textColumn = column.kind() == ExcelColumn.Kind.TEXT || column.kind() == ExcelColumn.Kind.CHOICE;
        if (textColumn && dangerousPrefix(text)) {
            return "以 = + - @ 开头的字会被 Excel 当成公式，不收；纯文字请在前面加英文单引号";
        }
        if (textColumn && text.startsWith("'") && dangerousPrefix(text.substring(1))) {
            text = text.substring(1).strip();
        }
        return column.readText(data, text);
    }

    /** 读文件用的 DataFormatter：数字按显示的字；公式格取 Excel 存下的结果，不重新算（RFC 034 §2.1） */
    static DataFormatter formatter() {
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        formatter.setUseCachedValuesForFormulaCells(true);
        return formatter;
    }

    /** 页面发回来的字和格子里的字一样处理：不换行空格算空白，去掉首尾空白 */
    static String clean(String text) {
        return text.replace('\u00a0', ' ').strip();
    }

    /**
     * 表头按名字对，不按位置：甲方调了列的顺序也能导（RFC 001 §9.3）。* 和空白不算，导出的文件（表头不带 *）改了也能导回来。
     * 问题记进 errors：缺了必填列、不认识的列、同一列出现两次。ignore 过的列认识、不读。
     * 返回 列号 → 列定义，只含能导入的列
     */
    private static <R> Map<Integer, ExcelColumn<R, ?>> readHeader(ExcelSchema<R> schema, Row header, DataFormatter formatter,
                                                                   String sheetName, List<ImportError> errors) {
        Map<Integer, ExcelColumn<R, ?>> columns = new LinkedHashMap<>();
        if (header == null) {
            errors.add(new ImportError(sheetName, 1, null, "第 1 行应该是表头，现在是空的。请用下载的模板来填"));
            return columns;
        }
        Map<String, ExcelColumn<R, ?>> byName = new HashMap<>();
        schema.columns().forEach(column -> {
            byName.put(normalizeHeader(column.header()), column);
            column.aliases().forEach(alias -> byName.put(normalizeHeader(alias), column));
        });

        Set<ExcelColumn<R, ?>> seen = new HashSet<>();
        for (Cell cell : header) {
            String text = textOf(cell, formatter);
            if (text.isEmpty() || schema.isIgnored(normalizeHeader(text))) {
                continue;
            }
            ExcelColumn<R, ?> column = byName.get(normalizeHeader(text));
            if (column == null) {
                errors.add(new ImportError(sheetName, 1, text, "不认识这一列：表头要和模板里的一样，用不上的列请整列删掉"));
            } else if (!seen.add(column)) {
                errors.add(new ImportError(sheetName, 1, column.header(), "这一列出现了两次"));
            } else if (column.importable()) {
                columns.put(cell.getColumnIndex(), column);
            }
            // 只导出的列（创建时间这些）：导出的文件改了再导回来时会带着，不读
        }
        for (ExcelColumn<R, ?> column : schema.importColumns()) {
            if (column.isRequired() && !seen.contains(column)) {
                errors.add(new ImportError(sheetName, 1, column.header(), "缺少这一列，它是必填的"));
            }
        }
        return columns;
    }

    /** 列名后面括号里的这些字不算（"单价（元）""分类（必填）"），规整时已经全角转半角、去了空白、转了小写 */
    private static final java.util.regex.Pattern HEADER_NOTE = java.util.regex.Pattern.compile(
            "\\((必填|选填|可选|非必填|必选|可不填|元|万元|元/件|人民币|rmb|%|天|个|件)\\)");

    /**
     * 表头比较时的规整（RFC 034 §2.1）：全角转半角（【】当括号），忽略 *（必填标记）和所有空白（有人在表头里换行），
     * 英文字母不分大小写，去掉末尾的冒号，去掉括号里的"必填""选填""元""%"这种
     */
    static String normalizeHeader(String header) {
        StringBuilder half = new StringBuilder(header.length());
        for (int i = 0; i < header.length(); i++) {
            char c = header.charAt(i);
            if (c >= '\uff01' && c <= '\uff5e') {
                c = (char) (c - 0xfee0);
            } else if (c == '【') {
                c = '(';
            } else if (c == '】') {
                c = ')';
            }
            half.append(c);
        }
        String text = half.toString().replace("*", "").replaceAll("[\\s\\u00a0\\u3000]+", "").toLowerCase(Locale.ROOT);
        text = HEADER_NOTE.matcher(text).replaceAll("");
        while (text.endsWith(":")) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }

    /** 单元格显示的文字，去掉首尾空白。网页上复制来的不换行空格（ ）也算空白 */
    static String textOf(Cell cell, DataFormatter formatter) {
        return formatter.formatCellValue(cell).replace(' ', ' ').strip();
    }

    static boolean dangerousPrefix(String value) {
        String start = value.replace(' ', ' ').stripLeading();
        return !start.isEmpty() && "=+-@".indexOf(start.charAt(0)) >= 0;
    }
}
