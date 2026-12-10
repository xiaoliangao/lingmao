package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.module.techpack.service.impl.CraftDoc.Cell;
import com.lingmao.scm.module.techpack.service.impl.CraftDoc.Grid;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.ClientAnchor;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.PrintSetup;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFClientAnchor;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFPicture;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;

/**
 * 工艺单导出 Excel（RFC 033 §4.1）：照 CraftDoc 画三页（尺寸表、车间缝制、后道），A4 横向、按宽度缩到一页宽，能直接打印。
 * 只是一份干净的工艺单：不分颜色、不加数据验证、不加隐藏页。logo（png、jpg）放在每页标题左边
 */
final class CraftExcelWriter {

    private static final String FONT = "微软雅黑";
    private static final byte[] BORDER = rgb("8C857B");
    private static final byte[] HEAD_FILL = rgb("E9E5DE");
    private static final byte[] BASE_FILL = rgb("F3D9B1");
    private static final byte[] TEXT_COLOR = rgb("22201D");
    /** 尺寸表从第几行起（0 标题、1 表头那一行、3 "尺寸表（单位 cm）"） */
    static final int TABLE_ROW = 4;
    /** 文字页从第几行起 */
    static final int TEXT_ROW = 3;
    /** logo 画多高（像素） */
    private static final double LOGO_PX = 36;

    /** logo：图片内容和 POI 的图片类型（Workbook.PICTURE_TYPE_PNG / JPEG） */
    record Logo(byte[] data, int type, int widthPx, int heightPx) {
    }

    private CraftExcelWriter() {
    }

    static byte[] write(CraftDoc doc, Logo logo) {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Styles styles = new Styles(wb);
            int logoIndex = logo == null ? -1 : wb.addPicture(logo.data(), logo.type());

            XSSFSheet sizes = wb.createSheet("尺寸表");
            Grid table = doc.sizeTable();
            int width = doc.emptyTable() ? 6 : Math.max(table.cols(), doc.vertical() ? 6 : 1);
            head(sizes, doc, width, styles, logo, logoIndex);
            put(sizes, TEXT_ROW, 0, "尺寸表（单位 cm）", styles.section);
            if (doc.emptyTable()) {
                put(sizes, TABLE_ROW, 0, "尺寸表没填", styles.plain);
            } else {
                grid(sizes, table, TABLE_ROW, styles);
                sizes.setRepeatingRows(new CellRangeAddress(TABLE_ROW, TABLE_ROW + table.headerRows() - 1, -1, -1));
            }
            widths(sizes, table, doc.emptyTable());
            print(sizes);

            for (CraftDoc.Page page : doc.pages()) {
                XSSFSheet sheet = wb.createSheet(page.title());
                head(sheet, doc, CraftDoc.TEXT_COLS, styles, logo, logoIndex);
                grid(sheet, page.grid(), TEXT_ROW, styles);
                widths(sheet, page.grid(), false);
                print(sheet);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("生成工艺单 Excel 失败", e);
        }
    }

    /** 第 0 行标题（logo 在左），第 1 行"款号：…　款式名称：…" */
    private static void head(XSSFSheet sheet, CraftDoc doc, int cols, Styles styles, Logo logo, int logoIndex) {
        put(sheet, 0, 0, doc.title(), styles.title);
        merge(sheet, 0, 0, 0, cols - 1);
        row(sheet, 0).setHeightInPoints(30);
        put(sheet, 1, 0, doc.headLine(), styles.headLine);
        merge(sheet, 1, 0, 1, cols - 1);
        row(sheet, 1).setHeightInPoints(cols < 8 ? 36 : 20);
        if (logo != null) {
            XSSFDrawing drawing = sheet.createDrawingPatriarch();
            XSSFClientAnchor anchor = new XSSFClientAnchor();
            anchor.setCol1(0);
            anchor.setRow1(0);
            anchor.setDx1(4 * 9525);
            anchor.setDy1(2 * 9525);
            anchor.setAnchorType(ClientAnchor.AnchorType.MOVE_DONT_RESIZE);
            XSSFPicture picture = drawing.createPicture(anchor, logoIndex);
            double scale = LOGO_PX / Math.max(1, logo.heightPx());
            picture.resize(scale);
        }
    }

    private static void grid(XSSFSheet sheet, Grid grid, int top, Styles styles) {
        for (int r = 0; r < grid.rows(); r++) {
            Float h = r < grid.heights().size() ? grid.heights().get(r) : null;
            if (h != null) {
                row(sheet, top + r).setHeightInPoints(h);
            }
        }
        for (Cell cell : grid.cells()) {
            XSSFCellStyle style = styles.of(cell.kind());
            // 合并的范围里每格都要有边框
            for (int r = 0; r < cell.rowSpan(); r++) {
                for (int c = 0; c < cell.colSpan(); c++) {
                    String text = r == 0 && c == 0 ? cell.text() : "";
                    if ("value".equals(cell.kind()) && text.matches("^\\d+(\\.\\d+)?$")) {
                        // 尺寸照数字写（Excel 里能算），"/" 照字写
                        var target = row(sheet, top + cell.row() + r).createCell(cell.col() + c);
                        target.setCellValue(Double.parseDouble(text));
                        target.setCellStyle(style);
                    } else {
                        put(sheet, top + cell.row() + r, cell.col() + c, text, style);
                    }
                }
            }
            merge(sheet, top + cell.row(), cell.col(), top + cell.row() + cell.rowSpan() - 1, cell.col() + cell.colSpan() - 1);
        }
    }

    private static void widths(XSSFSheet sheet, Grid grid, boolean empty) {
        if (empty) {
            for (int c = 0; c < 6; c++) {
                sheet.setColumnWidth(c, 12 * 256);
            }
            return;
        }
        for (int c = 0; c < grid.widths().size(); c++) {
            sheet.setColumnWidth(c, grid.widths().get(c) * 256);
        }
    }

    /** A4 横向、按宽度缩到一页宽（高度不限，接着下一页） */
    private static void print(XSSFSheet sheet) {
        PrintSetup ps = sheet.getPrintSetup();
        ps.setPaperSize(PrintSetup.A4_PAPERSIZE);
        ps.setLandscape(true);
        ps.setFitWidth((short) 1);
        ps.setFitHeight((short) 0);
        sheet.setFitToPage(true);
        sheet.setHorizontallyCenter(true);
        sheet.setMargin(org.apache.poi.ss.usermodel.PageMargin.LEFT, 0.4);
        sheet.setMargin(org.apache.poi.ss.usermodel.PageMargin.RIGHT, 0.4);
        sheet.setMargin(org.apache.poi.ss.usermodel.PageMargin.TOP, 0.5);
        sheet.setMargin(org.apache.poi.ss.usermodel.PageMargin.BOTTOM, 0.5);
    }

    private static XSSFRow row(XSSFSheet sheet, int r) {
        XSSFRow row = sheet.getRow(r);
        return row == null ? sheet.createRow(r) : row;
    }

    private static void put(XSSFSheet sheet, int r, int c, String text, XSSFCellStyle style) {
        var cell = row(sheet, r).createCell(c);
        cell.setCellValue(text == null ? "" : text);
        if (style != null) {
            cell.setCellStyle(style);
        }
    }

    private static void merge(XSSFSheet sheet, int r0, int c0, int r1, int c1) {
        if (r1 > r0 || c1 > c0) {
            sheet.addMergedRegionUnsafe(new CellRangeAddress(r0, r1, c0, c1));
        }
    }

    private static byte[] rgb(String hex) {
        return new byte[]{(byte) Integer.parseInt(hex.substring(0, 2), 16), (byte) Integer.parseInt(hex.substring(2, 4), 16),
                (byte) Integer.parseInt(hex.substring(4, 6), 16)};
    }

    /** 几种格子的样子：微软雅黑 10 号、细边框，表头暖灰底、基码浅橙底 */
    private static final class Styles {
        final XSSFCellStyle title;
        final XSSFCellStyle headLine;
        final XSSFCellStyle section;
        final XSSFCellStyle plain;
        private final Map<String, XSSFCellStyle> kinds = new HashMap<>();

        Styles(XSSFWorkbook wb) {
            XSSFFont normal = font(wb, 10, false);
            XSSFFont bold = font(wb, 10, true);
            title = style(wb, font(wb, 16, true), HorizontalAlignment.CENTER, false, null);
            headLine = style(wb, normal, HorizontalAlignment.LEFT, false, null);
            headLine.setWrapText(true);
            section = style(wb, font(wb, 11, true), HorizontalAlignment.LEFT, false, null);
            plain = style(wb, normal, HorizontalAlignment.LEFT, false, null);
            kinds.put("head", style(wb, bold, HorizontalAlignment.CENTER, true, HEAD_FILL));
            kinds.put("base", style(wb, bold, HorizontalAlignment.CENTER, true, BASE_FILL));
            kinds.put("part", style(wb, bold, HorizontalAlignment.CENTER, true, null));
            kinds.put("value", style(wb, normal, HorizontalAlignment.CENTER, true, null));
            kinds.put("tol", style(wb, normal, HorizontalAlignment.CENTER, true, null));
            kinds.put("method", style(wb, normal, HorizontalAlignment.LEFT, true, null));
            kinds.put("group", style(wb, bold, HorizontalAlignment.CENTER, true, HEAD_FILL));
            kinds.put("label", style(wb, bold, HorizontalAlignment.CENTER, true, null));
            XSSFCellStyle text = style(wb, normal, HorizontalAlignment.LEFT, true, null);
            text.setVerticalAlignment(VerticalAlignment.TOP);
            kinds.put("text", text);
        }

        XSSFCellStyle of(String kind) {
            return kinds.getOrDefault(kind, plain);
        }

        private static XSSFFont font(XSSFWorkbook wb, int size, boolean bold) {
            XSSFFont f = wb.createFont();
            f.setFontName(FONT);
            f.setFontHeightInPoints((short) size);
            f.setBold(bold);
            f.setColor(new XSSFColor(TEXT_COLOR, null));
            return f;
        }

        private static XSSFCellStyle style(XSSFWorkbook wb, XSSFFont font, HorizontalAlignment align, boolean box, byte[] fill) {
            XSSFCellStyle s = wb.createCellStyle();
            s.setFont(font);
            s.setAlignment(align);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            s.setWrapText(true);
            if (box) {
                XSSFColor color = new XSSFColor(BORDER, null);
                s.setBorderTop(BorderStyle.THIN);
                s.setBorderBottom(BorderStyle.THIN);
                s.setBorderLeft(BorderStyle.THIN);
                s.setBorderRight(BorderStyle.THIN);
                s.setTopBorderColor(color);
                s.setBottomBorderColor(color);
                s.setLeftBorderColor(color);
                s.setRightBorderColor(color);
            }
            if (fill != null) {
                s.setFillForegroundColor(new XSSFColor(fill, null));
                s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            }
            return s;
        }
    }

    static int pictureType(String ext) {
        return "png".equals(ext) ? Workbook.PICTURE_TYPE_PNG : Workbook.PICTURE_TYPE_JPEG;
    }
}
