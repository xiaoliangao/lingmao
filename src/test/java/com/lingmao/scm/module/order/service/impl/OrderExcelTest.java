package com.lingmao.scm.module.order.service.impl;

import com.lingmao.scm.common.excel.ImportSource;
import com.lingmao.scm.common.excel.Excel;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.order.dto.OrderSkuTemplateParseVO;
import com.lingmao.scm.module.style.dto.StyleOrderInfo;
import com.lingmao.scm.module.style.entity.StyleStatus;
import com.lingmao.scm.module.style.entity.TechPackStatus;
import com.lingmao.scm.module.style.service.StyleService;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.security.FieldPermissions;
import com.lingmao.scm.security.LoginUser;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** RFC 028 #5：真实 xlsx 的列名、数值校验、部分成功、价格权限和品类线边界。 */
@ExtendWith(MockitoExtension.class)
class OrderExcelTest {
    @Mock private StyleService styles;
    @Mock private DictDataService dicts;
    private OrderExcel excel;

    @BeforeEach
    void setUp() {
        excel = new OrderExcel(styles, dicts);
        login("line:APPAREL", FieldPermissions.ORDER);
        lenient().when(styles.productLines(any())).thenReturn(Map.of(1L, "APPAREL", 2L, "FOOTWEAR"));
        lenient().when(styles.orderInfos(any())).thenReturn(Map.of(1L, info()));
        lenient().when(styles.idsByCodes(any())).thenReturn(Map.of("A01", 1L, "SHOE", 2L));
        lenient().when(styles.idsBySkuCodes(any())).thenReturn(Map.of("A01-RED-M", 1L, "A01-RED-L", 1L,
                "A01-BLUE-M", 1L, "SHOE-RED-M", 2L));
    }

    @AfterEach
    void logout() { SecurityContextHolder.clearContext(); }

    @Test
    void template_onlyEnabledSkusAndSameFileAcceptedByListImport() throws Exception {
        byte[] bytes = excel.skuTemplate(List.of(1L, 1L));
        try (XSSFWorkbook book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet s = book.getSheetAt(0);
            assertThat(headers(s)).containsExactly("分单号", "合同号", "款号", "颜色", "尺码", "数量", "单价", "行交期", "SKU 码");
            assertThat(s.getLastRowNum()).isEqualTo(1);
            assertThat(s.getRow(1).getCell(2).getStringCellValue()).isEqualTo("A01");
            assertThat(s.getRow(1).getCell(3).getStringCellValue()).isEqualTo("红");
            assertThat(s.getRow(1).getCell(8).getStringCellValue()).isEqualTo("A01-RED-M");
            s.getRow(1).getCell(5, Row.MissingCellPolicy.CREATE_NULL_AS_BLANK).setCellValue(12);
            s.getRow(1).getCell(6, Row.MissingCellPolicy.CREATE_NULL_AS_BLANK).setCellValue("89.1234");
            s.getRow(1).getCell(7, Row.MissingCellPolicy.CREATE_NULL_AS_BLANK).setCellValue("2026/12/20");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            book.write(out);
            var parsed = excel.parseSkuTemplate(file(out.toByteArray()));
            assertThat(parsed.errors()).isEmpty();
            assertThat(parsed.rows()).containsExactly(new OrderSkuTemplateParseVO.Row(1L, 11L, 12,
                    new BigDecimal("89.1234"), LocalDate.of(2026, 12, 20)));
            assertThat(excel.read(ImportSource.file(file(out.toByteArray())))).singleElement().satisfies(order ->
                    assertThat(order.lines()).singleElement().satisfies(line -> assertThat(line.styleSkuId()).isEqualTo(11L)));
        }
    }

    @Test
    void parse_prefersSkuCodeAndFallsBackToStyleColorNameOrCode() throws Exception {
        var result = excel.parseSkuTemplate(workbook(new String[][]{
                {"款号", "颜色", "尺码", "数量", "单价", "行交期", "SKU 码"},
                {"错的款号", "错色", "XL", "12", "2.3456", "2026-12-20", "a01-red-m"},
                {"a01", "红", "m", "3", "", "", ""},
                {"A01", "red", "M", "4", "", "", ""},
                {"A01", "红", "M", "5", "", "", "不存在"}}));
        assertThat(result.rows()).extracting(OrderSkuTemplateParseVO.Row::qty).containsExactly(12, 3, 4);
        assertThat(result.rows()).extracting(OrderSkuTemplateParseVO.Row::styleSkuId).containsOnly(11L);
        assertThat(result.errors()).containsExactly(new OrderSkuTemplateParseVO.Error(5, "SKU 码不存在"));
    }

    @Test
    void parse_skipsBlankAndZeroButRejectsInvalidQtyPriceDateAndDisabledSku() throws Exception {
        var result = excel.parseSkuTemplate(workbook(new String[][]{
                {"SKU 码", "数量", "单价", "行交期"},
                {"不存在", "", "坏单价", "坏日期"},
                {"不存在", "0", "坏单价", "坏日期"},
                {"A01-RED-M", "1.5", "", ""},
                {"A01-RED-M", "-1", "", ""},
                {"A01-RED-M", "1", "1.12345", ""},
                {"A01-RED-M", "1", "", "2026-02-30"},
                {"A01-RED-L", "1", "", ""},
                {"A01-BLUE-M", "1", "", ""},
                {"A01-RED-M", "2", "", ""},
                {"A01-RED-M", "1", "10000000000", ""},
                {"A01-RED-M", "2147483647", "9999999999", ""},
                {"", "1", "", ""}}));
        assertThat(result.rows()).singleElement().satisfies(r -> assertThat(r.qty()).isEqualTo(2));
        assertThat(result.errors()).extracting(OrderSkuTemplateParseVO.Error::row).containsExactly(4, 5, 6, 7, 8, 9, 11, 12, 13);
        assertThat(result.errors()).extracting(OrderSkuTemplateParseVO.Error::message).anyMatch(s -> s.contains("整数"))
                .anyMatch(s -> s.contains("四位") || s.contains("4 位"))
                .anyMatch(s -> s.contains("停用")).anyMatch(s -> s.contains("金额超出"));
    }

    @Test
    void noPricePermission_omitsExportColumnAndIgnoresSubmittedPrice() throws Exception {
        login("line:APPAREL");
        try (XSSFWorkbook book = new XSSFWorkbook(new ByteArrayInputStream(excel.skuTemplate(List.of(1L))))) {
            assertThat(headers(book.getSheetAt(0))).containsExactly("分单号", "合同号", "款号", "颜色", "尺码", "数量", "行交期", "SKU 码");
        }
        var result = excel.parseSkuTemplate(workbook(new String[][]{{"SKU 码", "数量", "单价"}, {"A01-RED-M", "1", "不是价格"}}));
        assertThat(result.errors()).isEmpty();
        assertThat(result.rows()).singleElement().satisfies(r -> assertThat(r.price()).isNull());
    }

    @Test
    void lineOutsideScopeLooksMissingAndTemplateDoesNotExportPartialSelection() throws Exception {
        // 即使底层内部批量接口能查到线外款，也不向它取订单信息。
        var result = excel.parseSkuTemplate(workbook(new String[][]{
                {"款号", "颜色", "尺码", "SKU 码", "数量"},
                {"SHOE", "红", "M", "", "1"}, {"", "", "", "SHOE-RED-M", "1"}}));
        assertThat(result.rows()).isEmpty();
        assertThat(result.errors()).extracting(OrderSkuTemplateParseVO.Error::message).containsExactly("款号不存在", "SKU 码不存在");
        assertThatThrownBy(() -> excel.skuTemplate(List.of(1L, 2L))).isInstanceOf(BizException.class)
                .hasMessage("款式不存在").extracting("code").isEqualTo(404);
        assertThatThrownBy(() -> excel.skuTemplate(List.of())).isInstanceOf(BizException.class).hasMessage("请先选款式");
    }

    @Test
    void parse_reportsHeadersAndDisabledStyle() throws Exception {
        var badHeader = excel.parseSkuTemplate(workbook(new String[][]{{"SKU 码", "件数"}, {"A01-RED-M", "1"}}));
        assertThat(badHeader.errors()).singleElement().satisfies(e -> {
            assertThat(e.row()).isEqualTo(1);
            assertThat(e.message()).contains("不认识这一列", "缺少这一列");
        });
        StyleOrderInfo original = info();
        when(styles.orderInfos(any())).thenReturn(Map.of(1L, new StyleOrderInfo(1L, "A01", "测试款", null, null,
                StyleStatus.DRAFT, TechPackStatus.NONE, original.sizes(), original.colors(), original.skus(), null, null)));
        var draft = excel.parseSkuTemplate(workbook(new String[][]{{"SKU 码", "数量"}, {"A01-RED-M", "1"}}));
        assertThat(draft.rows()).isEmpty();
        assertThat(draft.errors()).singleElement().satisfies(e -> assertThat(e.message()).contains("草稿", "启用后才能下单"));
    }

    private static StyleOrderInfo info() {
        return new StyleOrderInfo(1L, "A01", "测试款", null, null, StyleStatus.ENABLED, TechPackStatus.NONE,
                List.of("M", "L"), List.of(new StyleOrderInfo.Color(21L, "RED", "红", null, true),
                new StyleOrderInfo.Color(22L, "BLUE", "蓝", null, false)),
                List.of(new StyleOrderInfo.Sku(11L, 21L, "M", "A01-RED-M", true, null),
                        new StyleOrderInfo.Sku(12L, 21L, "L", "A01-RED-L", false, null),
                        new StyleOrderInfo.Sku(13L, 22L, "M", "A01-BLUE-M", true, null)), null, null);
    }

    private static List<String> headers(Sheet sheet) {
        return StreamSupport.stream(sheet.getRow(0).spliterator(), false).map(c -> c.getStringCellValue()).toList();
    }

    private static void login(String... permissions) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser(1L, "unit"), null,
                Arrays.stream(permissions).map(SimpleGrantedAuthority::new).toList()));
    }

    private static MockMultipartFile file(byte[] bytes) { return new MockMultipartFile("file", "订单.xlsx", Excel.CONTENT_TYPE, bytes); }

    private static MockMultipartFile workbook(String[][] rows) throws Exception {
        try (XSSFWorkbook book = new XSSFWorkbook()) {
            Sheet sheet = book.createSheet("数据");
            for (int i = 0; i < rows.length; i++) {
                Row row = sheet.createRow(i);
                for (int j = 0; j < rows[i].length; j++) row.createCell(j).setCellValue(rows[i][j]);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            book.write(out);
            return file(out.toByteArray());
        }
    }
}
