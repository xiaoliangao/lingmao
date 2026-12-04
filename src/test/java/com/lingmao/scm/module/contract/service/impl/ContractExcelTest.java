package com.lingmao.scm.module.contract.service.impl;

import com.lingmao.scm.module.contract.entity.ContractFill;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 合同 Excel（RFC 020 §2）：读占位符、填值、{{明细}} 往下插行、下面的合并单元格跟着挪；金额大写 */
class ContractExcelTest {

    /** 规则：明细里可选的小数位按值收掉，整数不带小数点（Excel 里 #,##0.### 的 100 显示成 "100."）；单价至少两位 */
    @Test
    void render_detailNumbers_dropUnusedDecimals() throws IOException {
        byte[] xlsx = template(new String[][]{{"{{明细}}"}});
        ContractFill.Table table = new ContractFill.Table(List.of("物料", "数量", "单价"), Arrays.asList(null, "#,##0.###", "#,##0.00##"),
                List.of(List.of("织带", "100", "1.5"), List.of("纽扣", "1,101.6", "0.3456")), List.of("合计", "1,201.6", ""));

        byte[] out = ContractExcel.render(xlsx, new ContractFill(Map.of(), table));

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            Sheet s = wb.getSheetAt(0);
            assertThat(s.getRow(1).getCell(1).getCellStyle().getDataFormatString()).isEqualTo("#,##0");
            assertThat(s.getRow(1).getCell(2).getCellStyle().getDataFormatString()).isEqualTo("#,##0.00");
            assertThat(s.getRow(2).getCell(1).getCellStyle().getDataFormatString()).isEqualTo("#,##0.0");
            assertThat(s.getRow(2).getCell(2).getCellStyle().getDataFormatString()).isEqualTo("#,##0.0000");
            assertThat(s.getRow(3).getCell(1).getCellStyle().getDataFormatString()).isEqualTo("#,##0.0");
        }
        assertThat(ContractExcel.fit("#,##0.00", new BigDecimal("5"))).isEqualTo("#,##0.00");
        assertThat(ContractExcel.fit("#,##0", new BigDecimal("5.5"))).isEqualTo("#,##0");
    }

    /** 规则：占位符按出现顺序去重读出来，{{ 乙方 }} 两边的空格不算；{{明细}} 数出几个 */
    @Test
    void scan_namesInOrder_countsDetail() throws IOException {
        byte[] xlsx = template(new String[][]{{"合同编号：{{合同编号}}"}, {"乙方：{{ 乙方 }}，{{乙方名称}}"}, {"{{明细}}"}, {"{{乙方}}"}});

        ContractExcel.Scan scan = ContractExcel.scan(xlsx);

        assertThat(scan.names()).containsExactly("合同编号", "乙方", "乙方名称", "明细");
        assertThat(scan.detailCount()).isEqualTo(1);
    }

    /**
     * 规则：文字里的占位符换成值；一格只有 {{金额}} 的填成数字；{{明细}} 那一行当表头，下面插 行数 + 1 行（两行明细 + 合计），
     * 原来在下面的条款（合并了 A:D）、大写整体往下挪 3 行
     */
    @Test
    void render_fillsValuesAndExpandsDetail() throws IOException {
        byte[] xlsx;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("合同");
            s.createRow(0).createCell(0).setCellValue("合同编号：{{合同编号}}");
            s.createRow(1).createCell(0).setCellValue("乙方：{{乙方}}，电话 {{乙方电话}}");
            s.createRow(2).createCell(0).setCellValue("{{明细}}");
            Row amount = s.createRow(3);
            amount.createCell(0).setCellValue("金额：");
            amount.createCell(1).setCellValue("{{金额}}");
            s.createRow(4).createCell(0).setCellValue("{{条款}}");
            s.addMergedRegion(new CellRangeAddress(4, 4, 0, 3));
            s.createRow(5).createCell(0).setCellValue("大写：{{金额大写}}");
            xlsx = bytes(wb);
        }
        Map<String, String> values = new LinkedHashMap<>();
        values.put("合同编号", "HT202611300001");
        values.put("乙方", "示例制衣厂");
        values.put("乙方电话", "");
        values.put("金额", "12,345.60");
        values.put("条款", "按时交货");
        values.put("金额大写", "壹万贰仟叁佰肆拾伍元陆角整");
        ContractFill.Table table = new ContractFill.Table(List.of("颜色", "M", "合计"), Arrays.asList(null, "#,##0", "#,##0"),
                List.of(List.of("黑", "10", "10"), List.of("藏青", "1,200", "1,200")), List.of("合计", "1,210", "1,210"));

        byte[] out = ContractExcel.render(xlsx, new ContractFill(values, table));

        List<List<String>> rows = ContractExcel.dump(out);
        assertThat(rows.get(0)).containsExactly("合同编号：HT202611300001");
        assertThat(rows.get(1)).containsExactly("乙方：示例制衣厂，电话 ");
        assertThat(rows.get(2)).containsExactly("颜色", "M", "合计");
        assertThat(rows.get(3)).containsExactly("黑", "10", "10");
        assertThat(rows.get(4)).containsExactly("藏青", "1200", "1200");
        assertThat(rows.get(5)).containsExactly("合计", "1210", "1210");
        assertThat(rows.get(6)).containsExactly("金额：", "12345.6");
        assertThat(rows.get(7).getFirst()).isEqualTo("按时交货");
        assertThat(rows.get(8)).containsExactly("大写：壹万贰仟叁佰肆拾伍元陆角整");
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out))) {
            assertThat(wb.getSheetAt(0).getMergedRegions()).extracting(CellRangeAddress::formatAsString).containsExactly("A8:D8");
            assertThat(wb.getSheetAt(0).getRow(6).getCell(1).getCellStyle().getDataFormatString()).isEqualTo("#,##0.00");
        }
    }

    /** 规则：金额大写——中间的零只读一个、整节是零也读、角分 */
    @Test
    void rmbUpper() {
        assertThat(RmbUpper.of(new BigDecimal("12345.6"))).isEqualTo("壹万贰仟叁佰肆拾伍元陆角整");
        assertThat(RmbUpper.of(new BigDecimal("10005"))).isEqualTo("壹万零伍元整");
        assertThat(RmbUpper.of(new BigDecimal("100000005"))).isEqualTo("壹亿零伍元整");
        assertThat(RmbUpper.of(new BigDecimal("1010.05"))).isEqualTo("壹仟零壹拾元零伍分");
        assertThat(RmbUpper.of(new BigDecimal("0.5"))).isEqualTo("伍角整");
        assertThat(RmbUpper.of(BigDecimal.ZERO)).isEqualTo("零元整");
    }

    private static byte[] template(String[][] rows) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("合同");
            for (int i = 0; i < rows.length; i++) {
                Row r = s.createRow(i);
                for (int j = 0; j < rows[i].length; j++) {
                    r.createCell(j).setCellValue(rows[i][j]);
                }
            }
            return bytes(wb);
        }
    }

    private static byte[] bytes(XSSFWorkbook wb) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        wb.write(out);
        return out.toByteArray();
    }
}
