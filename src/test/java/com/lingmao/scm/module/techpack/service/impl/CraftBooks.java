package com.lingmao.scm.module.techpack.service.impl;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * 测试用工艺单：在代码里拼（仓库是公开的，甲方的原件不进仓库）。款号、部位、数都是编的。
 * 数字写成数字格，字写成字格，null 留空；"=..." 写成公式并算好存下结果（和 Excel 存的一样）
 */
final class CraftBooks {

    private final XSSFWorkbook wb = new XSSFWorkbook();
    private Sheet sheet;

    CraftBooks sheet(String name) {
        sheet = wb.createSheet(name);
        return this;
    }

    /** 从 (r, c) 起往右写一排 */
    CraftBooks row(int r, int c, Object... values) {
        Row row = sheet.getRow(r) == null ? sheet.createRow(r) : sheet.getRow(r);
        for (int i = 0; i < values.length; i++) {
            Object v = values[i];
            if (v == null) {
                continue;
            }
            Cell cell = row.createCell(c + i);
            if (v instanceof Number n) {
                cell.setCellValue(n.doubleValue());
            } else if (v instanceof String s && s.startsWith("=")) {
                cell.setCellFormula(s.substring(1));
            } else {
                cell.setCellValue(v.toString());
            }
        }
        return this;
    }

    /** 从 (r, c) 起往下写一列 */
    CraftBooks col(int r, int c, Object... values) {
        for (int i = 0; i < values.length; i++) {
            row(r + i, c, values[i]);
        }
        return this;
    }

    CraftBooks merge(int r0, int c0, int r1, int c1) {
        sheet.addMergedRegion(new CellRangeAddress(r0, r1, c0, c1));
        return this;
    }

    /** 存成 xlsx 再打开（公式存下算好的结果，和用户传上来的一样） */
    Workbook build() {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.getCreationHelper().createFormulaEvaluator().evaluateAll();
            wb.write(out);
            wb.close();
            return open(out.toByteArray());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Workbook open(byte[] xlsx) {
        try {
            return new XSSFWorkbook(new ByteArrayInputStream(xlsx));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
