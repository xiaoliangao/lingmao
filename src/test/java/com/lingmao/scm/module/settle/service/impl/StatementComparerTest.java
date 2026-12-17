package com.lingmao.scm.module.settle.service.impl;

import com.lingmao.scm.module.settle.dto.CompareResult.Outcome;
import com.lingmao.scm.module.settle.dto.CompareResult.Row;
import com.lingmao.scm.module.settle.entity.StatementItem;
import com.lingmao.scm.module.settle.entity.StatementSourceType;
import com.lingmao.scm.module.settle.service.impl.TheirSheetReader.TheirRow;
import org.apache.poi.ss.usermodel.Row.MissingCellPolicy;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/** 对方 Excel 对账单的读取和逐单比对（RFC 019 §5.3）：格式不固定，规则都在这两个类里 */
class StatementComparerTest {

    private static final LocalDate END = LocalDate.of(2026, 10, 31);
    private static final LocalDate ISSUE_DATE = LocalDate.of(2026, 12, 10);

    /**
     * 标题行在表头上面、表头带单位、"纽扣"不是扣款、写了"退货"的正数记负数、扣款行、合计行跳过、
     * 没写年份的日期按对账期间补、金额空着按数量 × 单价算
     */
    @Test
    void readsFreeFormSheet() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sh = wb.createSheet("10月");
            row(sh, 0, "某某辅料 10 月对账单");
            row(sh, 2, "送货日期", "送货单号", "品名", "规格", "数量", "单价", "金额（元）", "备注");
            row(sh, 3, "2026-10-05", "SH1005", "树脂纽扣", "18L", 100, 0.5, 50);
            row(sh, 4, "10/8", "SH1008", "织带", "", 20, 3, null);
            row(sh, 5, "10.12", "TH1012", "织带", "", 2, 3, 6, "退货");
            row(sh, 6, "10-20", "", "质量扣款", "", null, null, -30);
            row(sh, 7, "合计", "", "", "", null, null, 86);
            TheirSheetReader.Parsed p = TheirSheetReader.read(wb, END);

            assertThat(p.sheetName()).isEqualTo("10月");
            assertThat(p.rows()).extracting(TheirRow::rowNo, TheirRow::no, TheirRow::date, TheirRow::description, TheirRow::qty,
                    TheirRow::amount, TheirRow::deduct).containsExactly(
                    tuple(4, "SH1005", LocalDate.of(2026, 10, 5), "树脂纽扣 18L", new BigDecimal("100"), new BigDecimal("50"), false),
                    tuple(5, "SH1008", LocalDate.of(2026, 10, 8), "织带", new BigDecimal("20"), new BigDecimal("60"), false),
                    tuple(6, "TH1012", LocalDate.of(2026, 10, 12), "织带", new BigDecimal("-2"), new BigDecimal("-6"), false),
                    tuple(7, "", LocalDate.of(2026, 10, 20), "质量扣款", null, new BigDecimal("30"), true));
        }
    }

    /**
     * agy 复查 T-adeaba #2、#3、#6、#8、#9：合计写在单号列跳过；单号、日期纵向合并的取合并区第一行；
     * "扣款原因"是备注、"扣款金额"才是扣款，"Note""客户编号"不当单号；金额负、数量正的退货数量记负；
     * 有单号、有数量、金额 0 的行留着；公式算出来的金额按分落地
     */
    @Test
    void readsTotalsInNoColumn_mergedCells_oddHeaders() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sh = wb.createSheet("对账");
            row(sh, 0, "送货单号", "送货日期", "品名", "数量", "金额", "扣款原因", "扣款金额", "Note", "客户编号");
            row(sh, 1, "SH1", "2026-10-05", "面料", 10, 200, null, null, "first", "C001");
            row(sh, 2, null, null, "里布", 5, 150, null, null, null, "C001");
            sh.addMergedRegion(new CellRangeAddress(1, 2, 0, 0));
            sh.addMergedRegion(new CellRangeAddress(1, 2, 1, 1));
            row(sh, 3, "TH2", "10-20", "面料 退回", 2, -40);
            row(sh, 4, "SH3", "10-25", "延期", null, null, "延期两天", 30);
            row(sh, 5, "RK9", "10-26", "缺单价的料", 3, 0);
            row(sh, 6, "SH4", "10-27", "辅料", 3, 0.1 + 0.2);
            row(sh, 7, "合计", "", "", 23, 310.3, null, 30);
            TheirSheetReader.Parsed p = TheirSheetReader.read(wb, END);

            assertThat(p.rows()).extracting(TheirRow::rowNo, TheirRow::no, TheirRow::date, TheirRow::description, TheirRow::qty,
                    TheirRow::amount, TheirRow::deduct).containsExactly(
                    tuple(2, "SH1", LocalDate.of(2026, 10, 5), "面料", new BigDecimal("10"), new BigDecimal("200"), false),
                    tuple(3, "SH1", LocalDate.of(2026, 10, 5), "里布", new BigDecimal("5"), new BigDecimal("150"), false),
                    tuple(4, "TH2", LocalDate.of(2026, 10, 20), "面料 退回", new BigDecimal("-2"), new BigDecimal("-40"), false),
                    tuple(5, "SH3", LocalDate.of(2026, 10, 25), "延期", null, new BigDecimal("30"), true),
                    tuple(6, "RK9", LocalDate.of(2026, 10, 26), "缺单价的料", new BigDecimal("3"), new BigDecimal("0"), false),
                    tuple(7, "SH4", LocalDate.of(2026, 10, 27), "辅料", new BigDecimal("3"), new BigDecimal("0.3"), false));
        }
    }

    /** 没写年份的日期取离对账期间止最近的一年：12 月的账里"1-2"是下一年，1 月的账里"12-30"是上一年 */
    @Test
    void shortDate_takesNearestYear() {
        assertThat(TheirSheetReader.parseDate("1-2", LocalDate.of(2026, 12, 31))).isEqualTo(LocalDate.of(2027, 1, 2));
        assertThat(TheirSheetReader.parseDate("12月30日", LocalDate.of(2027, 1, 31))).isEqualTo(LocalDate.of(2026, 12, 30));
        assertThat(TheirSheetReader.parseDate("10.5", END)).isEqualTo(LocalDate.of(2026, 10, 5));
        assertThat(TheirSheetReader.parseDate("2-29", LocalDate.of(2028, 3, 31))).isEqualTo(LocalDate.of(2028, 2, 29));
    }

    /**
     * agy 复查 T-adeaba #7：对方单号写的是我方采购单号，一张采购单分三次送：按单号 + 日期分开，三张入库单各自对上，
     * 不合成一张只对上第一张
     */
    @Test
    void orderNoAcrossDeliveries_matchesEachReceipt() {
        List<StatementItem> ours = List.of(
                ordered(item(StatementSourceType.PURCHASE_IN, 1, "RK1", null, LocalDate.of(2026, 10, 5), "10", "1000", "0")),
                ordered(item(StatementSourceType.PURCHASE_IN, 2, "RK2", null, LocalDate.of(2026, 10, 12), "10", "1000", "0")),
                ordered(item(StatementSourceType.PURCHASE_IN, 3, "RK3", null, LocalDate.of(2026, 10, 20), "10", "1000", "0")));
        List<TheirRow> theirs = List.of(
                their(2, "CG1", LocalDate.of(2026, 10, 5), "10", "1000", false),
                their(3, "CG1", LocalDate.of(2026, 10, 12), "10", "1000", false),
                their(4, "CG1", LocalDate.of(2026, 10, 20), "10", "1000", false));

        StatementComparer.Compared c = StatementComparer.compare(theirs, ours);

        assertThat(c.rows()).extracting(Row::outcome, r -> r.ours().no())
                .containsExactly(tuple(Outcome.MATCH, "RK1"), tuple(Outcome.MATCH, "RK2"), tuple(Outcome.MATCH, "RK3"));
    }

    private static StatementItem ordered(StatementItem i) {
        i.setOrderNo("CG1");
        return i;
    }

    @Test
    void noHeader_saysWhatItNeeds() throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sh = wb.createSheet("x");
            row(sh, 0, "随便写的", "没有表头");
            assertThatThrownBy(() -> TheirSheetReader.read(wb, END)).hasMessageContaining("认不出对方对账单的表头");
        }
    }

    /**
     * 我方：入库单 RK1（两行，送货单号 SH1）、回货 HH1（3800，次品扣 76）、入库单 RK2（只有我方有）、扣款登记 100。
     * 对方：SH1 两行合起来多 10 元；HH1 按扣了次品的 3724 写（算一致，次品那 76 不再进扣款合计）；
     * 一张我方没有的 SH9；扣款写了 100。全部差额加起来 = 对方合计 − 我方实付
     */
    @Test
    void comparesByDocument() {
        LocalDate d5 = LocalDate.of(2026, 10, 5);
        List<StatementItem> ours = List.of(
                item(StatementSourceType.PURCHASE_IN, 1, "RK1", "SH1", d5, "10", "200", "0"),
                item(StatementSourceType.PURCHASE_IN, 1, "RK1", "SH1", d5, "5", "150", "0"),
                item(StatementSourceType.PRODUCTION_RECEIPT, 2, "HH1", null, LocalDate.of(2026, 10, 15), "100", "3800", "76"),
                item(StatementSourceType.PURCHASE_IN, 3, "RK2", null, LocalDate.of(2026, 10, 18), "7", "70", "0"),
                item(StatementSourceType.DEDUCTION, 4, null, null, LocalDate.of(2026, 10, 25), null, "0", "100"));
        List<TheirRow> theirs = List.of(
                their(2, "SH1", d5, "10", "200", false),
                their(3, "sh-1", d5, "5", "160", false),
                their(4, "", LocalDate.of(2026, 10, 16), "100", "3724", false),
                their(5, "SH9", LocalDate.of(2026, 10, 22), "3", "50", false),
                their(6, "", LocalDate.of(2026, 10, 25), null, "100", true));

        StatementComparer.Compared c = StatementComparer.compare(theirs, ours);

        assertThat(c.rows()).extracting(Row::key, Row::outcome, r -> r.ours() == null ? null : r.ours().no(), Row::diffAmount)
                .containsExactly(
                        tuple("1", Outcome.DIFF, "RK1", new BigDecimal("10")),
                        tuple("2", Outcome.MATCH, "HH1", new BigDecimal("0")),
                        tuple("3", Outcome.OURS_ONLY, "RK2", new BigDecimal("-70")),
                        tuple("4", Outcome.THEIRS_ONLY, null, new BigDecimal("50")),
                        tuple("5", Outcome.MATCH, null, new BigDecimal("0")));
        assertThat(c.theirTotal()).isEqualByComparingTo("4034");
        BigDecimal ourPayable = new BigDecimal("4220").subtract(new BigDecimal("176"));
        assertThat(c.rows().stream().map(Row::diffAmount).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(c.theirTotal().subtract(ourPayable));
    }

    @Test
    void issue22_negatedDeductionAndReturn_keepPositiveGoodsAndZeroDiff() throws Exception {
        List<StatementItem> ours = List.of(item(StatementSourceType.PURCHASE_IN, 1, "RK001", null, END, "10", "100", "0"));
        for (String note : List.of("正常", "本批不扣款", "无退货", "没有退货", "未扣款", "无需退货", "免扣款",
                "不用扣款", "不需退货", "非退货", "不需要扣款", "不再扣款", "未作扣款")) {
            var parsed = sheetRow(null, note, 100, null);
            var c = StatementComparer.compare(parsed, ours);
            assertThat(c.theirGoods()).as(note).isEqualByComparingTo("100");
            assertThat(c.theirDeduct()).as(note).isZero();
            assertThat(c.rows()).as(note).singleElement().satisfies(r -> {
                assertThat(r.outcome()).isEqualTo(Outcome.MATCH);
                assertThat(r.diffAmount()).isZero();
                assertThat(r.hint()).isNull();
            });
        }
    }

    @Test
    void issue22_typeOverridesNotes_deductionColumnAndNegativeAmountsStillWork() throws Exception {
        assertThat(sheetRow("退货", "正常", 100, null)).singleElement().satisfies(r -> {
            assertThat(r.amount()).isEqualByComparingTo("-100");
            assertThat(r.qty()).isEqualByComparingTo("-10");
            assertThat(r.hint()).isNull();
        });
        for (String type : List.of("货款", "送货", "发货", "出货", "入库", "收货", "销售", "正常")) {
            assertThat(sheetRow(type, "退货 扣款", 100, null)).singleElement().satisfies(r -> {
                assertThat(r.deduct()).isFalse();
                assertThat(r.amount()).isEqualByComparingTo("100");
                assertThat(r.hint()).isNull();
            });
        }
        var deduction = StatementComparer.compare(sheetRow(null, "扣款", 100, null), List.of());
        assertThat(deduction.theirGoods()).isZero();
        assertThat(deduction.theirDeduct()).isEqualByComparingTo("100");
        assertThat(deduction.rows().getFirst().hint()).contains("第 2 行", "扣款", "请核实");
        var returned = StatementComparer.compare(sheetRow(null, "退货", 100, null), List.of());
        assertThat(returned.theirGoods()).isEqualByComparingTo("-100");
        assertThat(returned.rows().getFirst().hint()).contains("第 2 行", "退货");
        assertThat(sheetRow(null, "退货", -100, null)).singleElement().satisfies(r -> {
            assertThat(r.amount()).isEqualByComparingTo("-100");
            assertThat(r.qty()).isEqualByComparingTo("-10");
        });
        var columns = StatementComparer.compare(sheetRow("货款", "不扣款", 100, 20), List.of());
        assertThat(columns.theirGoods()).isEqualByComparingTo("100");
        assertThat(columns.theirDeduct()).isEqualByComparingTo("20");
        assertThat(columns.rows()).allSatisfy(r -> assertThat(r.hint()).isNull());
        // issue #30：同一类词有否定又有肯定，保留原金额并请人核实。
        assertThat(sheetRow(null, "本批无退货；上批退货", 100, null)).singleElement().satisfies(r -> {
            assertThat(r.amount()).isEqualByComparingTo("100");
            assertThat(r.hint()).contains("退货", "看不出", "请核实");
        });
    }

    @Test
    void issue22_typeHeadersAreSeparate_noteInferencesAggregateAtMostThreeRows() throws Exception {
        for (String header : List.of("类型", "业务类型", "单据类型", "交易类型", "类别")) {
            assertThat(TheirSheetReader.classify(header)).isEqualTo(TheirSheetReader.Field.TYPE);
        }
        try (var wb = new XSSFWorkbook()) {
            var sh = wb.createSheet();
            row(sh, 0, "单号", "日期", "摘要", "金额", "备注");
            for (int i = 1; i <= 4; i++) row(sh, i, "SH1", END.toString(), "质量", 10, "扣款");
            var c = StatementComparer.compare(TheirSheetReader.read(wb, END).rows(), List.of());
            assertThat(c.rows()).singleElement().satisfies(r -> {
                assertThat(r.hint()).contains("第 2 行", "第 3 行", "第 4 行").doesNotContain("第 5 行");
            });
        }
    }

    @Test
    void issue22_realReturnsAreNotNegations_unknownCategoryAndDocumentNoStillInferWithHint() throws Exception {
        for (String note : List.of("不良退货", "不良品退货", "无纺布退货", "次品退回")) {
            assertThat(sheetRow(null, note, 100, null)).singleElement().satisfies(r -> {
                assertThat(r.amount()).as(note).isEqualByComparingTo("-100");
                assertThat(r.hint()).contains("退货");
            });
        }
        assertThat(sheetRow(null, "质量扣款", 100, null)).singleElement().satisfies(r -> assertThat(r.deduct()).isTrue());
        assertThat(sheetRow("辅料", "退货", 100, null)).singleElement().satisfies(r -> {
            assertThat(r.amount()).isEqualByComparingTo("-100");
            assertThat(r.hint()).contains("退货");
        });
        assertThat(sheetRow("无退货", "正常", 100, null)).singleElement().satisfies(r -> assertThat(r.amount()).isEqualByComparingTo("100"));
        try (var wb = new XSSFWorkbook()) {
            var sh = wb.createSheet();
            row(sh, 0, "单号", "金额");
            row(sh, 1, "退货单001", 100);
            assertThat(TheirSheetReader.read(wb, END).rows()).singleElement().satisfies(r -> {
                assertThat(r.amount()).isEqualByComparingTo("-100");
                assertThat(r.hint()).contains("退货");
            });
        }
    }

    private static List<TheirRow> sheetRow(String type, String note, int amount, Integer deduction) throws Exception {
        try (var wb = new XSSFWorkbook()) {
            var sh = wb.createSheet();
            row(sh, 0, "单号", "日期", "数量", "金额", "业务类型", "备注", "扣款金额");
            row(sh, 1, "RK001", END.toString(), 10, amount, type, note, deduction);
            return TheirSheetReader.read(wb, END).rows();
        }
    }

    @Test
    void issue30_requiredFourNegations_keepGoods100Deduction0Diff0MatchWithoutHint() throws Exception {
        for (String note : List.of("未发生退货", "无任何退货", "不涉及扣款", "未产生扣款")) {
            assertIssue30Negated(note);
        }
    }

    @Test
    void issue30_fillersConjunctionsAssumptionsAndAbsentSuffixes_areNegatedWithoutHint() throws Exception {
        for (String note : List.of("本批不扣款", "无退货", "没有发生过退货", "本批次未出现任何退货", "暂无退货",
                "尚未产生扣款", "无需进行退货处理", "不存在扣款", "未见退货", "不予扣款", "无退货、扣款",
                "不涉及退货及扣款", "如有退货另行结算", "退货：无", "退货0件", "扣款为0", "扣款：0.00元", "退货情况：暂无",
                "无退货/扣款", "无退货以及扣款", "无退货和扣款", "无退货与扣款", "无退货或扣款",
                "如果需要退货", "假如发生扣款", "倘若退货", "万一退货", "一旦退货", "若有扣款",
                "勿办理退货", "莫申请扣款", "毋安排退货", "退货数量是00.00PCS", "扣款费用：是：零元",
                "退货记录：没有", "退货事项为否", "退货：未发生", "退货〇次", "退货0KG", "退货0千克", "无 退货、扣款", "豁免扣款")) {
            assertIssue30Negated(note);
        }
    }

    private static void assertIssue30Negated(String note) throws Exception {
        var c = StatementComparer.compare(issue30Sheet("RK001", 100, "面料", note), List.of(issue31Ours(false).getFirst()));
        assertThat(c.theirGoods()).as("issue #30 否定保留货款：%s", note).isEqualByComparingTo("100");
        assertThat(c.theirDeduct()).as("issue #30 否定不记扣款：%s", note).isZero();
        assertThat(c.theirTotal()).as("issue #30 对方合计：%s", note).isEqualByComparingTo("100");
        assertThat(c.rows()).as("issue #30 否定正常配对：%s", note).singleElement().satisfies(r -> {
            assertThat(r.outcome()).as(note).isEqualTo(Outcome.MATCH);
            assertThat(r.diffAmount()).as(note).isZero();
            assertThat(r.hint()).as(note).isNull();
        });
    }

    @Test
    void issue30_unclearWording_keepsOriginalGoodsAndNamesActualKeywordForVerification() throws Exception {
        for (String note : List.of("未付款退货", "没有任何形式的扣款", "退货补发", "扣款冲回", "取消扣款", "本批无退货；上批退货",
                "是否退货：是", "退还扣款", "扣款返还", "扣款冲销", "扣款红冲", "扣款撤销", "扣款撤回", "放弃扣款", "扣款豁免",
                "退货重发", "退货补货", "退货补送", "退货换货", "退货再发", "未付款退料", "取消罚款", "本批无扣款；上批扣款",
                "是否（退货）", "无：退货")) {
            String word = note.contains("退货") ? "退货" : note.contains("退料") ? "退料" : note.contains("罚款") ? "罚款" : "扣款";
            var c = StatementComparer.compare(issue30Sheet("RK001", 100, "面料", note), List.of(issue31Ours(false).getFirst()));
            assertThat(c.theirGoods()).as("issue #30 看不出保留原金额：%s", note).isEqualByComparingTo("100");
            assertThat(c.theirDeduct()).as("issue #30 看不出不记扣款：%s", note).isZero();
            assertThat(c.rows()).as(note).singleElement().satisfies(r -> {
                assertThat(r.outcome()).isEqualTo(Outcome.MATCH);
                assertThat(r.diffAmount()).isZero();
                assertThat(r.hint()).as("issue #30 看不出提示实际关键词：%s", note).contains("第 2 行", "「" + word + "」", "看不出", "请核实");
            });
        }
    }

    @Test
    void issue30_realReturnsDeductionsAndMaterialNames_stillChangeAmountsWithInferenceHints() throws Exception {
        for (String note : List.of("退货", "不良品退货", "不良退货", "无纺布退货", "次品退回", "不织布退货", "不锈钢退货",
                "不干胶退货", "无缝退货", "无痕退货", "无尘退货", "无菌退货", "无甲醛退货", "无荧光退货", "无袖退货",
                "无领退货", "无弹退货", "无骨退货", "无钢圈退货", "非标退货", "免烫退货", "免熨退货")) {
            var parsed = issue30Sheet("RK001", 100, "面料", note);
            assertThat(parsed).as("issue #30 真实退货及实物词：%s", note).singleElement().satisfies(r -> {
                assertThat(r.amount()).isEqualByComparingTo("-100");
                assertThat(r.qty()).isEqualByComparingTo("-10");
                assertThat(r.deduct()).isFalse();
                assertThat(r.hint()).contains("记成了退货", "请核实").doesNotContain("看不出");
            });
            assertThat(StatementComparer.compare(parsed, List.of()).theirGoods()).as(note).isEqualByComparingTo("-100");
        }
        for (String note : List.of("扣款", "质量扣款", "扣款0.5元")) {
            var c = StatementComparer.compare(issue30Sheet("RK001", 100, "面料", note), List.of());
            assertThat(c.theirGoods()).as("issue #30 明确扣款：%s", note).isZero();
            assertThat(c.theirDeduct()).as(note).isEqualByComparingTo("100");
            assertThat(c.rows()).singleElement().satisfies(r -> assertThat(r.hint()).contains("记成了扣款", "请核实").doesNotContain("看不出"));
        }
        var documentNo = StatementComparer.compare(issue30Sheet("退货单001", 100, "面料"), List.of());
        assertThat(documentNo.theirGoods()).as("issue #30 单号列的退货仍成立").isEqualByComparingTo("-100");
        assertThat(documentNo.rows().getFirst().hint()).contains("「退货」", "记成了退货");
    }

    @Test
    void issue30_fieldAndSentenceBoundaries_preventNegationLeakingIntoAnotherCellOrSentence() throws Exception {
        for (List<TheirRow> parsed : List.of(issue30Sheet("RK001", 100, "面料", "无", "退货"),
                issue30Sheet("RK001", 100, "无", "退货"), issue30Sheet("退货单001", 100, "无"),
                issue30Sheet("RK001", 100, "面料", "无\n退货"), issue30Sheet("RK001", 100, "面料", "无，退货"),
                issue30Sheet("RK001", 100, "面料", "无,退货"), issue30Sheet("RK001", 100, "面料", "无。退货"),
                issue30Sheet("RK001", 100, "面料", "无;退货"), issue30Sheet("RK001", 100, "面料", "无！退货"),
                issue30Sheet("RK001", 100, "面料", "无!退货"), issue30Sheet("RK001", 100, "面料", "无？退货"),
                issue30Sheet("RK001", 100, "面料", "无?退货"))) {
            assertThat(parsed).as("issue #30 不跨格、不跨句否定").singleElement().satisfies(r -> {
                assertThat(r.amount()).isEqualByComparingTo("-100");
                assertThat(r.hint()).contains("记成了退货").doesNotContain("看不出");
            });
            assertThat(StatementComparer.compare(parsed, List.of()).theirGoods()).isEqualByComparingTo("-100");
        }
    }

    @Test
    void issue30_unclearHintsCombine_andAlreadyNegativeOrDeductionRowsDoNotGetReturnWarnings() throws Exception {
        var both = StatementComparer.compare(issue30Sheet("RK001", 100, "面料", "未付款退货；扣款冲回"), List.of());
        assertThat(both.theirGoods()).isEqualByComparingTo("100");
        assertThat(both.theirDeduct()).isZero();
        assertThat(both.rows().getFirst().hint()).isEqualTo("对方第 2 行摘要、备注里提到「扣款」，看不出是不是扣款，没按扣款算，请核实；"
                + "对方第 2 行摘要、备注里提到「退货」，看不出是不是退货，按原金额记了，请核实");
        var negative = StatementComparer.compare(issue30Sheet("RK001", -100, "面料", "未付款退货"), List.of());
        assertThat(negative.theirGoods()).isEqualByComparingTo("-100");
        assertThat(negative.rows().getFirst().hint()).isNull();
        assertThat(negative.rows().getFirst().their().qty()).isEqualByComparingTo("-10");
        var deducted = StatementComparer.compare(issue30Sheet("RK001", 100, "扣款", "退货补发"), List.of());
        assertThat(deducted.theirDeduct()).isEqualByComparingTo("100");
        assertThat(deducted.rows().getFirst().hint()).contains("记成了扣款").doesNotContain("看不出");
        var explicit = StatementComparer.compare(sheetRow("货款", "取消扣款；退货补发", 100, 20), List.of());
        assertThat(explicit.theirGoods()).isEqualByComparingTo("100");
        assertThat(explicit.theirDeduct()).isEqualByComparingTo("20");
        assertThat(explicit.rows()).allSatisfy(r -> assertThat(r.hint()).isNull());
    }

    @Test
    void issue30_review_commonReasonsAreAffirmative_andStillChangeReturnOrDeductionAmounts() throws Exception {
        for (String note : List.of("质量不合格退货", "规格不符退货", "颜色不对色退货", "不达标退货", "免费退货", "不含税退货",
                "交货不及时扣款", "未按时交货扣款", "不合格扣款", "不合格品退回", "未达标退货", "不一致退货", "不匹配退货",
                "不对版退货", "未按期交货扣款", "未及时交货扣款", "未税退货", "免检退货", "免税退货")) {
            boolean deduct = note.contains("扣款");
            var c = StatementComparer.compare(issue30Sheet("RK001", 100, "面料", note), List.of());
            assertThat(c.theirGoods()).as("issue #30 复审：原因词不否定业务，货款：%s", note).isEqualByComparingTo(deduct ? "0" : "-100");
            assertThat(c.theirDeduct()).as("issue #30 复审：原因词不否定业务，扣款：%s", note).isEqualByComparingTo(deduct ? "100" : "0");
            assertThat(c.rows()).singleElement().satisfies(r -> {
                assertThat(r.their().deduct()).as(note).isEqualTo(deduct);
                assertThat(r.hint()).as(note).contains("记成了" + (deduct ? "扣款" : "退货"), "请核实").doesNotContain("看不出");
            });
        }
    }

    @Test
    void issue30_review_classificationFillersAreNegated_beforeCheckingReasonExceptions() throws Exception {
        for (String note : List.of("不是退货", "不属于退货", "不按退货处理", "未按退货处理", "不作为扣款", "不视为退货",
                "不属退货", "不为退货", "不当作退货", "不按照退货处理")) {
            assertIssue30Negated(note);
        }
    }

    @Test
    void issue30_review_inabilityAndUnfulfilledRequirementsRemainUnclear() throws Exception {
        for (String note : List.of("无法退货", "未按约定退货", "未按要求退货")) {
            var c = StatementComparer.compare(issue30Sheet("RK001", 100, "面料", note), List.of(issue31Ours(false).getFirst()));
            assertThat(c.theirGoods()).as("issue #30 复审：不能把否定业务的用语加入原因词：%s", note).isEqualByComparingTo("100");
            assertThat(c.theirDeduct()).as(note).isZero();
            assertThat(c.rows()).singleElement().satisfies(r -> {
                assertThat(r.outcome()).as(note).isEqualTo(Outcome.MATCH);
                assertThat(r.hint()).as(note).contains("「退货」", "看不出", "请核实");
            });
        }
    }

    /** issue #30 的原始复现格式：同单号、同采购单号、同日 10 件 100 元，无类型列、无扣款列。 */
    private static List<TheirRow> issue30Sheet(String no, int amount, String summary, String... notes) throws Exception {
        try (var wb = new XSSFWorkbook()) {
            var sh = wb.createSheet();
            row(sh, 0, "单号", "采购单号", "日期", "数量", "金额", "摘要");
            row(sh, 1, no, "CG001", ISSUE_DATE.toString(), 10, amount, summary);
            for (int i = 0; i < notes.length; i++) {
                sh.getRow(0).createCell(6 + i).setCellValue("备注" + (i + 1));
                sh.getRow(1).createCell(6 + i).setCellValue(notes[i]);
            }
            return TheirSheetReader.read(wb, ISSUE_DATE).rows();
        }
    }

    @Test
    void issue31_addingOtherOrderDoesNotChangeAmbiguity_forOrderColumnOrDocumentNo() throws Exception {
        for (boolean orderInNo : List.of(false, true)) {
            var theirs = issue31Sheet(orderInNo ? "CG001" : "SH900", orderInNo ? null : "CG001", 10, 150);
            var before = StatementComparer.compare(theirs, issue31Ours(false));
            var after = StatementComparer.compare(theirs, issue31Ours(true));
            Row beforeRow = before.rows().stream().filter(r -> r.their() != null).findFirst().orElseThrow();
            Row afterRow = after.rows().stream().filter(r -> r.their() != null).findFirst().orElseThrow();
            assertThat(afterRow).as("issue #31 增删 CG002 不影响 CG001 的待核对状态，单号列=%s", orderInNo).isEqualTo(beforeRow);
            assertThat(afterRow.outcome()).isEqualTo(Outcome.THEIRS_ONLY);
            assertThat(afterRow.ours()).isNull();
            assertThat(afterRow.hint()).contains("CG001", "RK001", "RK002", "没自动配").doesNotContain("RK003");
            assertThat(after.rows()).filteredOn(r -> r.ours() != null && "RK003".equals(r.ours().no())).singleElement().satisfies(r -> {
                assertThat(r.outcome()).isEqualTo(Outcome.OURS_ONLY);
                assertThat(r.hint()).isNull();
            });
        }
    }

    @Test
    void issue31_shuffleBothSidesFiftyTimes_preservesPairsOutcomesDiffsAndAmbiguityHints() throws Exception {
        for (boolean orderInNo : List.of(false, true)) {
            var theirs = new java.util.ArrayList<>(issue31Sheet(orderInNo ? "CG001" : "SH900", orderInNo ? null : "CG001", 10, 150));
            // 第二条对方单据不参与日期窗口，保证打乱对方行序也确实发生了变化。
            theirs.add(their(3, "UNRELATED", ISSUE_DATE.minusDays(10), "3", "30", false));
            var ours = new java.util.ArrayList<>(issue31Ours(true));
            var expected = StatementComparer.compare(theirs, ours);
            var random = new java.util.Random(31);
            for (int i = 0; i < 50; i++) {
                java.util.Collections.shuffle(theirs, random);
                java.util.Collections.shuffle(ours, random);
                var actual = StatementComparer.compare(theirs, ours);
                assertThat(signatures(actual)).as("issue #31 双边打乱第 %s 次，单号列=%s", i, orderInNo).containsExactlyElementsOf(signatures(expected));
                assertThat(actual.rows()).extracting(Row::hint).containsExactlyElementsOf(expected.rows().stream().map(Row::hint).toList());
            }
        }
    }

    @Test
    void issue31_exactDocumentAndDeliveryNumbersStillWin_overConflictingOrderColumn() throws Exception {
        for (String no : List.of("RK003", "DEL003")) {
            var ours = issue31Ours(true);
            ours.getLast().setDeliveryNo("DEL003");
            var c = StatementComparer.compare(issue31Sheet(no, "CG001", 10, 150), ours);
            assertThat(c.rows()).filteredOn(r -> r.their() != null).singleElement().satisfies(r -> {
                assertThat(r.outcome()).as("issue #31 精确单号优先：%s", no).isEqualTo(Outcome.MATCH);
                assertThat(r.ours().no()).isEqualTo("RK003");
                assertThat(r.hint()).isNull();
            });
        }
    }

    @Test
    void issue31_missingOrUnknownOrder_keepsDateQuantityAndAmountFallbacks() throws Exception {
        for (String orderNo : new String[]{null, "SUPPLIER-UNKNOWN"}) {
            for (int qty : List.of(10, 15)) {
                var c = StatementComparer.compare(issue31Sheet("SH900", orderNo, qty, 150), issue31Ours(true));
                assertThat(c.rows()).filteredOn(r -> r.their() != null).singleElement().satisfies(r -> {
                    assertThat(r.ours().no()).as("issue #31 未填或我方没有的采购单仍可按日期数量/金额配：%s，数量 %s", orderNo, qty).isEqualTo("RK003");
                    assertThat(r.outcome()).isEqualTo(qty == 10 ? Outcome.MATCH : Outcome.DIFF);
                    assertThat(r.hint()).isNull();
                });
            }
        }
    }

    @Test
    void issue31_allRecognizedOrdersAcrossDocumentLinesParticipate_afterNormalization() throws Exception {
        try (var wb = new XSSFWorkbook()) {
            var sh = wb.createSheet();
            row(sh, 0, "单号", "采购单号", "日期", "数量", "金额");
            row(sh, 1, "SH900", "SUPPLIER-UNKNOWN", ISSUE_DATE.toString(), 3, 30);
            row(sh, 2, "SH900", "cg-001", ISSUE_DATE.toString(), 3, 30);
            row(sh, 3, "SH900", "cg_002", ISSUE_DATE.toString(), 4, 40);
            var ours = issue31Ours(true);
            ours.getFirst().setQty(new BigDecimal("20"));
            ours.get(1).setQty(new BigDecimal("20"));
            ours.getLast().setAmount(new BigDecimal("100"));
            ours.getLast().setBizDate(ISSUE_DATE.minusDays(10));
            var c = StatementComparer.compare(TheirSheetReader.read(wb, ISSUE_DATE).rows(), ours);
            assertThat(c.rows()).filteredOn(r -> r.their() != null).singleElement().satisfies(r -> {
                assertThat(r.ours().no()).as("issue #31 所有行的已知采购单都参与第一轮，不能丢失 CG002 后落到日期窗口匹配").isEqualTo("RK003");
                assertThat(r.outcome()).isEqualTo(Outcome.MATCH);
            });
        }
    }

    @Test
    void issue31_reverseCandidatesRespectOrderConstraint_inQuantityAndAmountPasses() throws Exception {
        for (int qty : List.of(10, 15)) {
            var constrained = issue31Sheet("SH900", "CG001", qty, 150).getFirst();
            var unconstrained = issue31Sheet("SH901", null, qty, 150).getFirst();
            var c = StatementComparer.compare(List.of(constrained, unconstrained), issue31Ours(true));
            assertThat(c.rows()).filteredOn(r -> r.their() != null && "SH901".equals(r.their().no())).singleElement().satisfies(r -> {
                assertThat(r.ours().no()).as("issue #31 反向候选也排除不允许跨单的 SH900，数量 %s", qty).isEqualTo("RK003");
                assertThat(r.hint()).isNull();
            });
            assertThat(c.rows()).filteredOn(r -> r.their() != null && "SH900".equals(r.their().no())).singleElement().satisfies(r -> {
                assertThat(r.outcome()).isEqualTo(Outcome.THEIRS_ONLY);
                assertThat(r.hint()).contains("RK001", "RK002").doesNotContain("RK003");
            });
        }
    }

    private static List<TheirRow> issue31Sheet(String no, String orderNo, int qty, int amount) throws Exception {
        try (var wb = new XSSFWorkbook()) {
            var sh = wb.createSheet();
            row(sh, 0, "单号", "采购单号", "日期", "数量", "金额");
            row(sh, 1, no, orderNo, ISSUE_DATE.toString(), qty, amount);
            return TheirSheetReader.read(wb, ISSUE_DATE).rows();
        }
    }

    private static List<StatementItem> issue31Ours(boolean includeOtherOrder) {
        var ours = new java.util.ArrayList<>(List.of(
                item(StatementSourceType.PURCHASE_IN, 1, "RK001", null, ISSUE_DATE, "10", "100", "0"),
                item(StatementSourceType.PURCHASE_IN, 2, "RK002", null, ISSUE_DATE, "10", "200", "0")));
        ours.forEach(i -> i.setOrderNo("CG001"));
        if (includeOtherOrder) {
            var other = item(StatementSourceType.PURCHASE_IN, 3, "RK003", null, ISSUE_DATE, "10", "150", "0");
            other.setOrderNo("CG002");
            ours.add(other);
        }
        return ours;
    }

    @Test
    void issue24_exactMatchesReservedBeforeWeakMatches_inEitherExcelOrder() throws Exception {
        List<StatementItem> ours = List.of(
                ordered(item(StatementSourceType.PURCHASE_IN, 1, "RK001", null, END, "10", "100", "0")),
                ordered(item(StatementSourceType.PURCHASE_IN, 2, "RK002", null, END, "10", "200", "0")));
        for (boolean reverse : List.of(false, true)) {
            try (var wb = new XSSFWorkbook()) {
                var sh = wb.createSheet();
                row(sh, 0, "单号", "采购单号", "日期", "数量", "金额");
                row(sh, reverse ? 2 : 1, "SH002", "CG1", END.toString(), 10, 200);
                row(sh, reverse ? 1 : 2, "RK001", "CG1", END.toString(), 10, 100);
                var c = StatementComparer.compare(TheirSheetReader.read(wb, END).rows(), ours);
                assertThat(c.rows()).allSatisfy(r -> {
                    assertThat(r.outcome()).isEqualTo(Outcome.MATCH);
                    assertThat(r.diffAmount()).isZero();
                });
                assertThat(c.rows()).anySatisfy(r -> {
                    assertThat(r.their().no()).isEqualTo("RK001");
                    assertThat(r.ours().no()).isEqualTo("RK001");
                });
            }
        }
    }

    @Test
    void issue24_differentAmountsWithEqualRankRemainUnmatchedAndHintOnBothSides() {
        var ours = List.of(
                ordered(item(StatementSourceType.PURCHASE_IN, 1, "RK001", null, END, "10", "100", "0")),
                ordered(item(StatementSourceType.PURCHASE_IN, 2, "RK002", null, END, "10", "200", "0")));
        var c = StatementComparer.compare(List.of(their(2, "CG1", END, "10", "150", false)), ours);
        assertThat(c.rows()).extracting(Row::outcome).containsExactlyInAnyOrder(Outcome.THEIRS_ONLY, Outcome.OURS_ONLY, Outcome.OURS_ONLY);
        assertThat(c.rows()).allSatisfy(r -> assertThat(r.hint()).contains("CG1", "RK001", "RK002", "没自动配"));
    }

    @Test
    void issue24_shuffleFiftyTimes_keepsPairsOutcomesAndAmountDifferences() {
        var ours = List.of(
                ordered(item(StatementSourceType.PURCHASE_IN, 1, "RK001", null, END, "10", "100", "0")),
                ordered(item(StatementSourceType.PURCHASE_IN, 2, "RK002", null, END, "10", "200", "0")),
                ordered(item(StatementSourceType.PRODUCTION_RECEIPT, 3, "HH003", null, END.minusDays(1), "20", "500", "50")),
                item(StatementSourceType.PURCHASE_IN, 4, "RK004", null, END.minusDays(8), "5", "75", "0"));
        var theirs = new java.util.ArrayList<>(List.of(
                new TheirRow(2, "SH002", "CG1", END, null, BigDecimal.TEN, null, new BigDecimal("200"), false, null),
                their(3, "RK001", END, "10", "100", false),
                new TheirRow(4, "SH003", "CG1", END.minusDays(1), null, new BigDecimal("20"), null, new BigDecimal("450"), false, null),
                their(5, "OTHER", END.minusDays(9), "5", "76", false)));
        var expected = signatures(StatementComparer.compare(theirs, ours));
        var random = new java.util.Random(24);
        for (int i = 0; i < 50; i++) {
            java.util.Collections.shuffle(theirs, random);
            assertThat(signatures(StatementComparer.compare(theirs, ours))).containsExactlyElementsOf(expected);
        }
    }

    @Test
    void issue24_reverseTieAlsoBlocksAndMutualPairsRepeatUntilResolved() {
        var ours = List.of(item(StatementSourceType.PURCHASE_IN, 1, "RK001", null, END, "10", "100", "0"));
        var tied = StatementComparer.compare(List.of(their(2, "SH1", END, "10", "90", false),
                their(3, "SH2", END, "10", "110", false)), ours);
        assertThat(tied.rows()).extracting(Row::outcome).containsExactlyInAnyOrder(Outcome.THEIRS_ONLY, Outcome.THEIRS_ONLY, Outcome.OURS_ONLY);
        assertThat(tied.rows()).allSatisfy(r -> assertThat(r.hint()).contains("对方有 2 处", "RK001", "没自动配"));
        var iterativeOurs = List.of(ordered(item(StatementSourceType.PURCHASE_IN, 1, "RK001", null, END, "10", "100", "0")),
                ordered(item(StatementSourceType.PURCHASE_IN, 2, "RK002", null, END, "10", "200", "0")));
        var iterative = StatementComparer.compare(List.of(their(2, "CG1", END, "10", "100", false),
                new TheirRow(3, "SH2", "CG1", END, null, BigDecimal.TEN, null, new BigDecimal("300"), false, null)), iterativeOurs);
        assertThat(iterative.rows()).extracting(r -> r.ours().no()).containsExactlyInAnyOrder("RK001", "RK002");
    }

    @Test
    void issue24_economicallyIdenticalTiesMatchStablyWithoutHints_afterShuffling() {
        var ours = List.of(ordered(item(StatementSourceType.PURCHASE_IN, 1, "RK001", null, END, "10", "100", "0")),
                ordered(item(StatementSourceType.PURCHASE_IN, 2, "RK002", null, END, "10.000", "100.00", "0")));
        var theirs = new java.util.ArrayList<>(List.of(
                new TheirRow(2, "SH001", "CG1", END, null, BigDecimal.TEN, null, new BigDecimal("100"), false, null),
                new TheirRow(3, "SH002", "CG1", END, null, BigDecimal.TEN, null, new BigDecimal("100"), false, null)));
        var expected = signatures(StatementComparer.compare(theirs, ours));
        for (int i = 0; i < 20; i++) {
            java.util.Collections.shuffle(theirs, new java.util.Random(i));
            var c = StatementComparer.compare(theirs, ours);
            assertThat(signatures(c)).containsExactlyElementsOf(expected);
            assertThat(c.rows()).hasSize(2).allSatisfy(r -> {
                assertThat(r.outcome()).isEqualTo(Outcome.MATCH);
                assertThat(r.hint()).isNull();
            });
        }
    }

    @Test
    void issue24_ambiguityHintNamesQuantityAndAmountSteps_andNetAmountBreaksEquivalence() {
        var differentAmounts = List.of(item(StatementSourceType.PURCHASE_IN, 1, "RK001", null, END, "10", "100", "0"),
                item(StatementSourceType.PURCHASE_IN, 2, "RK002", null, END, "10", "200", "0"));
        assertThat(StatementComparer.compare(List.of(their(2, "SH1", END, "10", "150", false)), differentAmounts).rows())
                .allSatisfy(r -> assertThat(r.hint()).contains("日期前后 3 天内有 2 张数量一样的", "RK001", "RK002").doesNotContain("采购单"));
        var differentQty = List.of(item(StatementSourceType.PURCHASE_IN, 1, "RK001", null, END, "10", "100", "0"),
                item(StatementSourceType.PURCHASE_IN, 2, "RK002", null, END, "20", "100", "0"));
        assertThat(StatementComparer.compare(List.of(their(2, "SH1", END, "15", "100", false)), differentQty).rows())
                .allSatisfy(r -> assertThat(r.hint()).contains("日期前后 3 天内有 2 张金额一样的").doesNotContain("采购单"));
        var differentNet = List.of(ordered(item(StatementSourceType.PRODUCTION_RECEIPT, 1, "HH001", null, END, "10", "100", "10")),
                ordered(item(StatementSourceType.PRODUCTION_RECEIPT, 2, "HH002", null, END, "10", "100", "20")));
        assertThat(StatementComparer.compare(List.of(their(2, "CG1", END, "10", "150", false)), differentNet).rows())
                .filteredOn(r -> r.ours() == null || r.ours().sourceType() != StatementSourceType.DEDUCTION)
                .allSatisfy(r -> assertThat(r.hint()).contains("没自动配"));
    }

    private static List<String> signatures(StatementComparer.Compared c) {
        return c.rows().stream().map(r -> (r.their() == null ? "" : r.their().no()) + "->"
                + (r.ours() == null ? "" : r.ours().no()) + ":" + r.outcome() + ":" + r.diffAmount().toPlainString()).sorted().toList();
    }

    private static StatementItem item(StatementSourceType type, long sourceId, String no, String delivery, LocalDate date, String qty,
                                      String amount, String deduct) {
        StatementItem i = new StatementItem();
        i.setSourceType(type);
        i.setSourceId(sourceId);
        i.setSourceNo(no);
        i.setDeliveryNo(delivery);
        i.setBizDate(date);
        i.setQty(qty == null ? null : new BigDecimal(qty));
        i.setAmount(new BigDecimal(amount));
        i.setDeductAmount(new BigDecimal(deduct));
        return i;
    }

    private static TheirRow their(int rowNo, String no, LocalDate date, String qty, String amount, boolean deduct) {
        return new TheirRow(rowNo, no, "", date, null, qty == null ? null : new BigDecimal(qty), null, new BigDecimal(amount), deduct, null);
    }

    private static void row(Sheet sh, int r, Object... values) {
        org.apache.poi.ss.usermodel.Row row = sh.createRow(r);
        for (int c = 0; c < values.length; c++) {
            Object v = values[c];
            if (v == null) {
                continue;
            }
            var cell = row.getCell(c, MissingCellPolicy.CREATE_NULL_AS_BLANK);
            if (v instanceof Number n) {
                cell.setCellValue(n.doubleValue());
            } else {
                cell.setCellValue(v.toString());
            }
        }
    }
}
