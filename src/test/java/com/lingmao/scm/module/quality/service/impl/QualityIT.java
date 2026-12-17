package com.lingmao.scm.module.quality.service.impl;

import com.lingmao.scm.IntegrationTest;
import com.lingmao.scm.TestColors;
import com.lingmao.scm.TestIdentity;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.quality.dto.QcCreatedVO;
import com.lingmao.scm.module.quality.dto.QcPendingQuery;
import com.lingmao.scm.module.quality.dto.QcPendingRow;
import com.lingmao.scm.module.quality.dto.QcQuery;
import com.lingmao.scm.module.quality.dto.QcReq;
import com.lingmao.scm.module.quality.dto.QcReworkReq;
import com.lingmao.scm.module.quality.dto.QcReworkQuery;
import com.lingmao.scm.module.quality.dto.QcRowVO;
import com.lingmao.scm.module.quality.dto.QcSourceVO;
import com.lingmao.scm.module.quality.dto.QcStatQuery;
import com.lingmao.scm.module.quality.dto.QcSupplierStat;
import com.lingmao.scm.module.quality.entity.QcKind;
import com.lingmao.scm.module.quality.entity.QcResult;
import com.lingmao.scm.module.quality.service.QcInspectionService;
import com.lingmao.scm.module.settle.dto.DeductionQuery;
import com.lingmao.scm.module.settle.dto.DeductionReq;
import com.lingmao.scm.module.settle.dto.DeductionRowVO;
import com.lingmao.scm.module.settle.dto.StatementCreateReq;
import com.lingmao.scm.module.settle.service.DeductionService;
import com.lingmao.scm.module.settle.service.StatementService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/**
 * 质检在真库上（RFC 019 §6）：待检的 SQL（最近的采购入库、回货，返修完成的再列出来）、部分唯一索引（来料只验一次）、
 * 回货不合格 → 返修 → 返修完成 → 第 2 次验、质量扣款和扣款登记、对账单的联动，问题类型数组读写、品类线
 */
@IntegrationTest
class QualityIT {

    private static final List<String> PERMS = List.of("quality:inspection:list", "quality:inspection:edit",
            "settle:deduction:list", "settle:deduction:edit", "settle:statement:list", "settle:statement:edit", "data:all");

    @Autowired
    private QcInspectionService qcService;
    @Autowired
    private DeductionService deductionService;
    @Autowired
    private StatementService statementService;
    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void logout() {
        TestIdentity.clear();
    }

    /** 供应商、加工厂共用 partnerId；到货日期含两端，单边日期也生效，不扩大最近 30 天的待检来源 */
    @Test
    void pending_filtersPartnerAndInclusiveArrivalDates() {
        Fixture f = fixture();
        LocalDate today = LocalDate.now();
        long start = purchaseIn(f, "RKSTART" + f.tag, today.minusDays(3));
        long end = receipt(f, "HHEND" + f.tag, today.minusDays(1), 20);
        purchaseIn(f, "RKBEFORE" + f.tag, today.minusDays(4));
        receipt(f, "HHAFTER" + f.tag, today, 20);
        purchaseIn(f, "RKOLD" + f.tag, today.minusDays(45));
        QcPendingQuery query = new QcPendingQuery();
        query.setCompanyId(f.company);
        query.setDateFrom(today.minusDays(3));
        query.setDateTo(today.minusDays(1));

        assertThat(qcService.pending(query).getList()).extracting(QcPendingRow::getSourceNo)
                .containsExactly("HHEND" + f.tag, "RKSTART" + f.tag);
        query.setPartnerId(f.supplier);
        assertThat(qcService.pending(query).getList()).singleElement().satisfies(row -> {
            assertThat(row.getSourceId()).isEqualTo(start);
            assertThat(row.getKind()).isEqualTo(QcKind.INCOMING);
        });
        query.setPartnerId(f.factory);
        assertThat(qcService.pending(query).getList()).singleElement().satisfies(row -> {
            assertThat(row.getSourceId()).isEqualTo(end);
            assertThat(row.getKind()).isEqualTo(QcKind.FINAL);
        });
        query.setKind(QcKind.INCOMING);
        assertThat(qcService.pending(query).getTotal()).isZero();
        query.setKind(null);
        query.setDateTo(null);
        assertThat(qcService.pending(query).getList()).extracting(QcPendingRow::getSourceNo)
                .containsExactly("HHAFTER" + f.tag, "HHEND" + f.tag);
        query.setPartnerId(f.supplier);
        query.setDateFrom(null);
        query.setDateTo(today.minusDays(3));
        assertThat(qcService.pending(query).getList()).extracting(QcPendingRow::getSourceNo)
                .containsExactly("RKSTART" + f.tag, "RKBEFORE" + f.tag);
        query.setDateFrom(today.minusDays(60));
        assertThat(qcService.pending(query).getList()).extracting(QcPendingRow::getSourceNo)
                .doesNotContain("RKOLD" + f.tag);
    }

    /**
     * 前天入库一张面料、回货 200 件 → 都在待检 → 来料让步接收扣 50，再验一次 1000 →
     * 回货第 1 次不合格扣 150（扣款登记上是"质检登记的"，那边不能改）→ 安排返修 → 返修中不能再验 → 返修完成又在待检（第 2 次）→
     * 第 2 次合格 → 不在待检了；供应商质量按家统计、问题类型数一遍 →
     * 生成面料厂的对账单把扣款拉进去 → 质检改扣款金额、删记录都报 1000，只改问题可以（扣款原因不动）
     */
    @Test
    void inspectReworkAndDeduct() {
        Fixture f = fixture();
        LocalDate today = LocalDate.now();
        long doc = purchaseIn(f, "RK" + f.tag, today.minusDays(2));
        long receipt = receipt(f, "HH" + f.tag, today.minusDays(2), 200);
        purchaseIn(f, "RKOLD" + f.tag, today.minusDays(45));   // 太早的不列

        QcPendingQuery pq = new QcPendingQuery();
        pq.setKeyword(f.tag);
        pq.setSize(50);
        assertThat(qcService.pending(pq).getList()).extracting(QcPendingRow::getKind, QcPendingRow::getSourceNo,
                        r -> n(r.getLotQty()), QcPendingRow::getUnit, QcPendingRow::getAttemptNo)
                .containsExactlyInAnyOrder(tuple(QcKind.INCOMING, "RK" + f.tag, "15", "METER", 1),
                        tuple(QcKind.FINAL, "HH" + f.tag, "200", "PIECE", 1));

        // 来料：让步接收扣 50；同一张再验一次 1000
        QcSourceVO src = qcService.source(QcKind.INCOMING, doc);
        assertThat(src.getAqlSample()).isEqualByComparingTo("3");   // 批量 15 → 抽 3、允收 0
        QcCreatedVO incoming = qcService.create(new QcReq(null, QcKind.INCOMING, doc, today.minusDays(1), new BigDecimal("3"),
                BigDecimal.ONE, QcResult.CONCESSION, List.of("COLOR", "FABRIC"), "卡其色轻微色差", null, new BigDecimal("50")));
        assertThatThrownBy(() -> qcService.create(new QcReq(null, QcKind.INCOMING, doc, today, BigDecimal.ONE, null,
                QcResult.PASS, null, null, null, null))).hasMessageContaining("已经验过了（" + incoming.no() + "）");

        // 回货第 1 次不合格，扣 150
        QcCreatedVO first = qcService.create(new QcReq(null, QcKind.FINAL, receipt, today.minusDays(1), new BigDecimal("32"),
                new BigDecimal("4"), QcResult.FAIL, List.of("WORKMANSHIP"), "领口不平 4 件", null, new BigDecimal("150")));
        QcRowVO row = qcService.detail(first.id());
        assertThat(row.getAttemptNo()).isEqualTo(1);
        assertThat(row.getAcceptQty()).isEqualByComparingTo("2");
        assertThat(row.getDefectTypes()).containsExactly("WORKMANSHIP");
        assertThat(row.getDeductAmount()).isEqualByComparingTo("150");
        DeductionQuery dq = new DeductionQuery();
        dq.setPartnerId(f.factory);
        DeductionRowVO ded = deductionService.page(dq).getList().getFirst();
        assertThat(ded.getSourceType()).isEqualTo("QC_INSPECTION");
        assertThat(ded.getRefNo()).isEqualTo(first.no());
        assertThat(ded.getReason()).isEqualTo("质检 " + first.no() + "：尾期验货不合格，领口不平 4 件");
        assertThatThrownBy(() -> deductionService.update(ded.getId(), new DeductionReq(ded.getVersion(), f.company, f.factory,
                today, BigDecimal.TEN, "改", null))).hasMessageContaining("是质检记录 " + first.no() + " 登记的");

        // 返修 → 返修中不能再验 → 返修完成，又在待检、第 2 次
        assertThat(qcService.reworks(reworkQuery(f.company)).getList()).extracting(QcRowVO::getNo).containsExactly(first.no());
        int v = qcService.rework(first.id(), new QcReworkReq(row.getVersion(), "领口拆了重上，工厂 3 天后送回"));
        assertThatThrownBy(() -> qcService.source(QcKind.FINAL, receipt)).hasMessageContaining("在返修");
        assertThatThrownBy(() -> qcService.delete(first.id())).hasMessageContaining("已经安排了返修，不能删");
        qcService.reworkDone(first.id(), new QcReworkReq(v, null));
        assertThat(qcService.reworks(reworkQuery(f.company)).getList()).isEmpty();
        assertThat(qcService.pending(pq).getList()).extracting(QcPendingRow::getSourceNo, QcPendingRow::getAttemptNo)
                .containsExactly(tuple("HH" + f.tag, 2));
        QcCreatedVO second = qcService.create(new QcReq(null, QcKind.FINAL, receipt, today, new BigDecimal("32"), BigDecimal.ONE,
                QcResult.PASS, null, null, null, null));
        assertThat(qcService.detail(second.id()).getAttemptNo()).isEqualTo(2);
        assertThat(qcService.pending(pq).getList()).isEmpty();

        // 列表、供应商质量
        QcQuery q = new QcQuery();
        q.setKeyword(f.tag);
        assertThat(qcService.page(q).getList()).extracting(QcRowVO::getNo).containsExactly(second.no(), first.no(), incoming.no());
        QcStatQuery sq = new QcStatQuery();
        sq.setCompanyId(f.company);
        List<QcSupplierStat> stats = qcService.supplierStats(sq).getList();
        assertThat(stats).extracting(QcSupplierStat::getPartnerId, QcSupplierStat::getInspectCount, QcSupplierStat::getFailCount,
                        QcSupplierStat::getConcessionCount, s -> n(s.getDeductAmount()), QcSupplierStat::getTopDefects)
                .containsExactlyInAnyOrder(tuple(f.factory, 2L, 1L, 0L, "150", List.of("WORKMANSHIP")),
                        tuple(f.supplier, 1L, 0L, 1L, "50", List.of("COLOR", "FABRIC")));

        // 对账单拉进了来料的扣款：金额不能改、记录不能删；只改问题可以，扣款原因不动
        statementService.create(new StatementCreateReq(f.company, f.supplier, today.minusDays(10), today, null));
        QcRowVO in = qcService.detail(incoming.id());
        assertThat(in.getDeductStatementNo()).startsWith("DZ");
        assertThatThrownBy(() -> qcService.update(incoming.id(), new QcReq(in.getVersion(), null, null, in.getInspectDate(),
                new BigDecimal("3"), BigDecimal.ONE, QcResult.CONCESSION, List.of("COLOR"), "卡其色轻微色差", null, new BigDecimal("80"))))
                .hasMessageContaining("已经进了对账单 " + in.getDeductStatementNo());
        assertThatThrownBy(() -> qcService.delete(incoming.id())).hasMessageContaining("已经进了对账单");
        qcService.update(incoming.id(), new QcReq(in.getVersion(), null, null, in.getInspectDate(), new BigDecimal("3"), BigDecimal.ONE,
                QcResult.CONCESSION, List.of("COLOR"), "卡其色轻微色差，客户同意接收", null, new BigDecimal("50")));
        Map<String, Object> d = jdbc.queryForMap("SELECT amount, reason FROM stl_deduction WHERE id = ?", in.getDeductionId());
        assertThat((BigDecimal) d.get("amount")).isEqualByComparingTo("50");
        assertThat(d.get("reason")).isEqualTo("质检 " + incoming.no() + "：来料检验让步接收，卡其色轻微色差");
        assertThat(qcService.detail(incoming.id()).getDefectTypes()).containsExactly("COLOR");
    }

    /** 品类线：只看鞋类的人看不到服装生产单的回货验货，来料检验（不分线）照样看得到；记服装回货的验货 404 */
    @Test
    void lineScope_hidesOtherLines() {
        Fixture f = fixture();
        LocalDate today = LocalDate.now();
        long doc = purchaseIn(f, "RK" + f.tag, today.minusDays(1));
        long receipt = receipt(f, "HH" + f.tag, today.minusDays(1), 50);
        qcService.create(new QcReq(null, QcKind.INCOMING, doc, today, BigDecimal.ONE, null, QcResult.PASS, null, null, null, null));
        qcService.create(new QcReq(null, QcKind.MIDDLE, f.prdOrder, today, new BigDecimal("8"), null, QcResult.PASS, null, null, null, null));

        TestIdentity.login(f.user, TestIdentity.withLines(List.of("quality:inspection:list", "quality:inspection:edit", "line:FOOTWEAR")));
        QcQuery q = new QcQuery();
        q.setKeyword(f.tag);
        assertThat(qcService.page(q).getList()).extracting(QcRowVO::getKind).containsExactly(QcKind.INCOMING);
        QcPendingQuery pq = new QcPendingQuery();
        pq.setKeyword(f.tag);
        assertThat(qcService.pending(pq).getList()).isEmpty();
        assertThatThrownBy(() -> qcService.source(QcKind.FINAL, receipt)).isInstanceOf(BizException.class).hasMessage("回货单不存在");

        // 来料检验谁都能记，但扣款是供应商的钱：供应商不在我的线里，不能带扣款（agy T-e035d4 #4）
        jdbc.update("UPDATE sup_supplier SET product_lines = '{APPAREL}' WHERE id = ?", f.supplier);
        TestIdentity.login(f.user, TestIdentity.withLines(List.of("quality:inspection:list", "quality:inspection:edit",
                "settle:deduction:list", "settle:deduction:edit", "line:FOOTWEAR")));
        long doc2 = purchaseIn(f, "RK2" + f.tag, today.minusDays(1));
        assertThatThrownBy(() -> qcService.create(new QcReq(null, QcKind.INCOMING, doc2, today, new BigDecimal("3"), BigDecimal.ONE,
                QcResult.CONCESSION, List.of("COLOR"), "色差", null, new BigDecimal("20"))))
                .hasMessageContaining("不在你管的品类线里");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM qc_inspection WHERE inv_doc_id = ?", Long.class, doc2)).isZero();
    }

    @Test
    void issue25_reworkPagesHaveSeparateTotals_homepageScopeAndCompletionStayAligned() {
        Fixture f = fixture();
        var pendingIds = new java.util.ArrayList<Long>();
        var workingIds = new java.util.ArrayList<Long>();
        for (int i = 0; i < 5; i++) {
            long receipt = receipt(f, "HHPAGE" + f.tag + i, LocalDate.now(), 20);
            var created = qcService.create(new QcReq(null, QcKind.FINAL, receipt, LocalDate.now(), BigDecimal.TEN,
                    BigDecimal.ONE, QcResult.FAIL, List.of("WORKMANSHIP"), "需要返修", null, null));
            if (i < 3) pendingIds.add(created.id());
            else {
                qcService.rework(created.id(), new QcReworkReq(qcService.detail(created.id()).getVersion(), "返修"));
                workingIds.add(created.id());
            }
        }
        var q = reworkQuery(f.company);
        q.setSize(2);
        assertThat(qcService.reworks(q).getTotal()).isEqualTo(3);
        assertThat(qcService.reworks(q).getList()).extracting(QcRowVO::getId).containsExactlyElementsOf(pendingIds.subList(0, 2));
        q.setPage(2);
        assertThat(qcService.reworks(q).getList()).extracting(QcRowVO::getId).containsExactly(pendingIds.getLast());
        q.setStatus(QcReworkQuery.Status.REWORKING);
        q.setPage(1);
        assertThat(qcService.reworks(q).getTotal()).isEqualTo(2);
        assertThat(qcService.reworks(q).getList()).extracting(QcRowVO::getId).containsExactlyElementsOf(workingIds);
        q.setSize(1);
        q.setPage(2);
        assertThat(qcService.reworks(q).getList()).extracting(QcRowVO::getId).containsExactly(workingIds.getLast());
        assertThat(qcService.reworks(new QcReworkQuery()).getTotal()).isEqualTo(qcService.reworkPendingCount());
        qcService.reworkDone(workingIds.getFirst(), new QcReworkReq(qcService.detail(workingIds.getFirst()).getVersion(), null));
        q.setPage(1);
        assertThat(qcService.reworks(q).getTotal()).isEqualTo(1);
        q.setStatus(QcReworkQuery.Status.PENDING);
        assertThat(qcService.reworks(q).getTotal()).isEqualTo(3);
        long arranging = pendingIds.getFirst();
        qcService.rework(arranging, new QcReworkReq(qcService.detail(arranging).getVersion(), "现在安排"));
        assertThat(qcService.reworks(q).getTotal()).isEqualTo(2);
        q.setStatus(QcReworkQuery.Status.REWORKING);
        assertThat(qcService.reworks(q).getTotal()).isEqualTo(2);
        q.setStatus(QcReworkQuery.Status.PENDING);
        assertThat(qcService.reworks(q).getTotal()).isEqualTo(2);
        assertThat(qcService.reworks(new QcReworkQuery()).getTotal()).isEqualTo(qcService.reworkPendingCount());
        jdbc.update("UPDATE prd_receipt SET status = 'VOIDED' WHERE id = (SELECT prd_receipt_id FROM qc_inspection WHERE id = ?)", pendingIds.getLast());
        assertThat(qcService.reworks(q).getTotal()).isEqualTo(1);
        var scoped = new java.util.ArrayList<>(PERMS);
        scoped.add("line:FOOTWEAR");
        TestIdentity.login(f.user, scoped);
        assertThat(qcService.reworks(q).getTotal()).isZero();
        assertThat(qcService.reworks(new QcReworkQuery()).getTotal()).isEqualTo(qcService.reworkPendingCount());
        TestIdentity.login(f.user, PERMS);
        q.setCompanyId(-1L);
        assertThat(qcService.reworks(q).getTotal()).isZero();
    }

    @Test
    void issue27_supplierStatsPageAllSuppliers_stableTiesAndSameFiltersForCountAndRows() {
        Fixture f = fixture();
        var partners = new java.util.ArrayList<Long>();
        for (int i = 0; i < 3; i++) {
            long partner = jdbc.queryForObject("INSERT INTO sup_supplier(code, name, short_name, status, settle_method, tax_pct) VALUES (?, ?, ?, 'ACTIVE', 'MONTHLY', 13) RETURNING id",
                    Long.class, "ITQSTAT" + f.tag + i, "IT 统计" + i, "IT 统计" + i);
            partners.add(partner);
            long receipt = receipt(f, "HHSTAT" + f.tag + i, LocalDate.now(), 20);
            var created = qcService.create(new QcReq(null, QcKind.FINAL, receipt, LocalDate.now(), BigDecimal.TEN,
                    BigDecimal.ONE, QcResult.FAIL, List.of("WORKMANSHIP"), "做工", null, null));
            jdbc.update("UPDATE qc_inspection SET partner_id = ? WHERE id = ?", partner, created.id());
        }
        long doc = purchaseIn(f, "RKSTAT" + f.tag, LocalDate.now());
        qcService.create(new QcReq(null, QcKind.INCOMING, doc, LocalDate.now(), BigDecimal.TEN, BigDecimal.ZERO,
                QcResult.PASS, null, null, null, null));
        QcStatQuery q = new QcStatQuery();
        q.setCompanyId(f.company);
        q.setKind(QcKind.FINAL);
        q.setSize(2);
        for (int repeat = 0; repeat < 3; repeat++) {
            q.setPage(1);
            assertThat(qcService.supplierStats(q).getTotal()).isEqualTo(3);
            assertThat(qcService.supplierStats(q).getList()).extracting(QcSupplierStat::getPartnerId)
                    .containsExactlyElementsOf(partners.subList(0, 2));
            q.setPage(2);
            assertThat(qcService.supplierStats(q).getList()).singleElement().satisfies(r -> {
                assertThat(r.getPartnerId()).isEqualTo(partners.getLast());
                assertThat(r.getTopDefects()).containsExactly("WORKMANSHIP");
            });
        }
        q.setPage(1);
        q.setKind(QcKind.INCOMING);
        assertThat(qcService.supplierStats(q).getTotal()).isEqualTo(1);
        assertThat(qcService.supplierStats(q).getList()).singleElement().satisfies(r -> assertThat(r.getPartnerId()).isEqualTo(f.supplier));
        q.setDateTo(LocalDate.now().minusDays(1));
        q.setDateFrom(LocalDate.now().minusDays(10));
        assertThat(qcService.supplierStats(q).getTotal()).isZero();
        q.setDateTo(LocalDate.now());
        q.setCompanyId(-1L);
        assertThat(qcService.supplierStats(q).getTotal()).isZero();
        q.setCompanyId(f.company);
        q.setKind(QcKind.FINAL);
        var scoped = new java.util.ArrayList<>(PERMS);
        scoped.add("line:FOOTWEAR");
        TestIdentity.login(f.user, scoped);
        assertThat(qcService.supplierStats(q).getTotal()).isZero();
        q.setKind(QcKind.INCOMING);
        assertThat(qcService.supplierStats(q).getTotal()).isEqualTo(1);
    }

    record Fixture(String tag, long company, long user, long supplier, long factory, long warehouse, long materialSku,
                   long styleSku, long prdOrder, long prdOrderItem) {
    }

    private Fixture fixture() {
        String s = String.valueOf(ThreadLocalRandom.current().nextInt(100_000, 1_000_000));
        long company = jdbc.queryForObject("INSERT INTO bas_company (code, name, short_name) VALUES (?, ?, ?) RETURNING id",
                Long.class, "Q" + s.substring(1), "IT 质检主体" + s, "IT 质检主体" + s);
        long user = jdbc.queryForObject(
                "INSERT INTO sys_user (username, password, nickname, default_company_id) VALUES (?, 'x', ?, ?) RETURNING id",
                Long.class, "it-qc-" + s, "IT 质检" + s, company);
        long supplier = jdbc.queryForObject("""
                INSERT INTO sup_supplier (code, name, short_name, status, settle_method, tax_pct)
                VALUES (?, ?, ?, 'ACTIVE', 'MONTHLY', 13) RETURNING id""", Long.class, "ITQS" + s, "IT 质检面料" + s + "厂", "IT 质检面料" + s);
        long factory = jdbc.queryForObject("""
                INSERT INTO sup_supplier (code, name, short_name, status, settle_method, tax_pct)
                VALUES (?, ?, ?, 'ACTIVE', 'MONTHLY', 3) RETURNING id""", Long.class, "ITQF" + s, "IT 质检制衣" + s + "厂", "IT 质检制衣" + s);
        long warehouse = jdbc.queryForObject("INSERT INTO bas_warehouse (code, name, type) VALUES (?, ?, 'MATERIAL') RETURNING id",
                Long.class, "ITQW" + s, "IT 质检仓" + s);
        long materialCategory = jdbc.queryForObject(
                "INSERT INTO bas_material_category (name, level) VALUES (?, 1) RETURNING id", Long.class, "IT 质检物料" + s);
        long material = jdbc.queryForObject("""
                INSERT INTO bas_material (code, name, category_id, material_type, stock_unit, purchase_unit, reserve_pct)
                VALUES (?, ?, ?, 'FABRIC', 'METER', 'METER', 0) RETURNING id""", Long.class, "ITQM" + s, "IT 质检卡其布" + s, materialCategory);
        long color = TestColors.insert(jdbc, "IT 质检色" + s);
        long materialSku = jdbc.queryForObject("INSERT INTO bas_material_sku (material_id, code, color_id) VALUES (?, ?, ?) RETURNING id",
                Long.class, material, "ITQM" + s + "-A", color);
        long sizeGroup = jdbc.queryForObject("INSERT INTO bas_size_group (name, base_size) VALUES (?, 'M') RETURNING id",
                Long.class, "IT 质检尺码" + s);
        jdbc.update("INSERT INTO bas_size_group_item (size_group_id, seq, size_code) VALUES (?, 1, 'M')", sizeGroup);
        long category = jdbc.queryForObject("INSERT INTO bas_category (name, level) VALUES (?, 1) RETURNING id", Long.class, "IT 质检品类" + s);
        long style = jdbc.queryForObject("""
                INSERT INTO sty_style (code, name, style_class, brand, category_id, year, season, source, size_group_id, status)
                VALUES (?, 'IT 质检款', 'FS', 'IT', ?, 2026, 'AUTUMN', 'OWN', ?, 'ENABLED') RETURNING id""",
                Long.class, "ITQT" + s, category, sizeGroup);
        long styleSku = jdbc.queryForObject("INSERT INTO sty_style_sku (style_id, code, color_id, size_code) VALUES (?, ?, ?, 'M') RETURNING id",
                Long.class, style, "ITQT" + s + "-A-M", color);
        long order = jdbc.queryForObject("""
                INSERT INTO ord_order (no, company_id, order_type, order_date, required_date, sales_id, merch_id, status)
                VALUES (?, ?, 'STOCK', current_date, current_date + 60, ?, ?, 'APPROVED') RETURNING id""",
                Long.class, "DDQ" + s, company, user, user);
        long orderItem = jdbc.queryForObject("""
                INSERT INTO ord_order_item (order_id, seq, style_id, style_sku_id, qty) VALUES (?, 1, ?, ?, 200) RETURNING id""",
                Long.class, order, style, styleSku);
        long pack = jdbc.queryForObject(
                "INSERT INTO tp_tech_pack (style_id, stage, version, status) VALUES (?, 'PROD', 1, 'EFFECTIVE') RETURNING id", Long.class, style);
        long prd = jdbc.queryForObject("""
                INSERT INTO prd_order (no, company_id, kind, factory_id, process_mode, order_id, style_id, tech_pack_id, order_date, due_date,
                                       unit_price, tax_pct, merch_id, settle_method, status, total_qty)
                VALUES (?, ?, 'OUTSOURCE', ?, 'CMT', ?, ?, ?, current_date - 30, current_date + 30, 38, 3, ?, 'MONTHLY', 'RUNNING', 200)
                RETURNING id""", Long.class, "JGQ" + s, company, factory, order, style, pack, user);
        long prdItem = jdbc.queryForObject("""
                INSERT INTO prd_order_item (prd_order_id, seq, order_item_id, style_sku_id, qty) VALUES (?, 1, ?, ?, 200) RETURNING id""",
                Long.class, prd, orderItem, styleSku);
        TestIdentity.grant(jdbc, user, PERMS);
        TestIdentity.login(user, PERMS);
        TestIdentity.company(company);
        return new Fixture(s, company, user, supplier, factory, warehouse, materialSku, styleSku, prd, prdItem);
    }

    /** 已审核的采购入库：两行 10 米 + 5 米，按采购单价 20 */
    private long purchaseIn(Fixture f, String no, LocalDate date) {
        long doc = jdbc.queryForObject("""
                INSERT INTO inv_doc (no, company_id, kind, doc_type, status, source_type, source_no, partner_id, doc_date, to_warehouse_id, create_by)
                VALUES (?, ?, 'IN', 'PURCHASE_IN', 'APPROVED', 'PURCHASE_ORDER', ?, ?, ?, ?, ?) RETURNING id""", Long.class,
                no, f.company, "CGQ" + f.tag, f.supplier, date, f.warehouse, f.user);
        int seq = 1;
        for (String qty : List.of("10", "5")) {
            BigDecimal q = new BigDecimal(qty);
            jdbc.update("""
                    INSERT INTO inv_doc_item (doc_id, seq, material_sku_id, qty, purchase_unit, purchase_qty, conversion_factor,
                                              purchase_price, price, amount)
                    VALUES (?, ?, ?, ?, 'METER', ?, 1, 20, 20, ?)""", doc, seq++, f.materialSku, q, q, q.multiply(BigDecimal.valueOf(20)));
        }
        return doc;
    }

    /** 已登记的回货单 */
    private long receipt(Fixture f, String no, LocalDate date, int qty) {
        long r = jdbc.queryForObject("""
                INSERT INTO prd_receipt (no, company_id, prd_order_id, receipt_date, status) VALUES (?, ?, ?, ?, 'APPROVED') RETURNING id""",
                Long.class, no, f.company, f.prdOrder, date);
        jdbc.update("""
                INSERT INTO prd_receipt_item (receipt_id, seq, prd_order_item_id, style_sku_id, qty, defect_qty) VALUES (?, 1, ?, ?, ?, 0)""",
                r, f.prdOrderItem, f.styleSku, qty);
        return r;
    }

    private static QcReworkQuery reworkQuery(Long company) {
        QcReworkQuery q = new QcReworkQuery();
        q.setCompanyId(company);
        return q;
    }

    private static String n(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }
}
