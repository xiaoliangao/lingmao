package com.lingmao.scm.module.settle.service.impl;

import com.lingmao.scm.IntegrationTest;
import com.lingmao.scm.TestColors;
import com.lingmao.scm.TestIdentity;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.llm.OcrTaskVO;
import com.lingmao.scm.common.page.PageQuery;
import com.lingmao.scm.common.scope.DeploymentNamespace;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.biz.dto.DocRef;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.ReferenceService;
import com.lingmao.scm.module.inventory.service.InvDocService;
import com.lingmao.scm.module.settle.dto.CompareNotesReq;
import com.lingmao.scm.module.settle.dto.CompareResult;
import com.lingmao.scm.module.settle.dto.CompareTableReq;
import com.lingmao.scm.module.settle.dto.DeductionQuery;
import com.lingmao.scm.module.settle.dto.DeductionReq;
import com.lingmao.scm.module.settle.dto.DeductionRowVO;
import com.lingmao.scm.module.settle.dto.PendingMonth;
import com.lingmao.scm.module.settle.dto.PendingMonthQuery;
import com.lingmao.scm.module.settle.dto.PendingStatementQuery;
import com.lingmao.scm.module.settle.dto.PendingStatementRow;
import com.lingmao.scm.module.settle.dto.RecognizeReq;
import com.lingmao.scm.module.settle.dto.StatementCreateReq;
import com.lingmao.scm.module.settle.dto.StatementCreatedVO;
import com.lingmao.scm.module.settle.dto.StatementDetailVO;
import com.lingmao.scm.module.settle.dto.StatementItemVO;
import com.lingmao.scm.module.settle.dto.StatementItemsReq;
import com.lingmao.scm.module.settle.dto.StatementQuery;
import com.lingmao.scm.module.settle.dto.StatementRowVO;
import com.lingmao.scm.module.settle.entity.StatementSourceType;
import com.lingmao.scm.module.settle.entity.StatementStatus;
import com.lingmao.scm.module.settle.service.DeductionService;
import com.lingmao.scm.module.settle.service.StatementService;
import com.lingmao.scm.module.system.dto.AiModelReq;
import com.lingmao.scm.module.system.dto.FileVO;
import com.lingmao.scm.module.system.service.AiModelService;
import com.lingmao.scm.module.system.service.AiSwitchService;
import com.lingmao.scm.module.system.service.FileService;
import com.lingmao.scm.module.system.service.UploadStore;
import com.lingmao.scm.module.system.service.impl.JdbcUploadCatalog;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * 供应商对账在真库上（RFC 019 §5）：拉单据的 SQL（采购单位、退货负数、回货按生产单单价、次品扣款），
 * 部分唯一索引锁单据（同时生成只有一张成功），入库单反审核被拦（1005），比对结果存进 JSONB 再读出来，
 * 差异写了说明才能确认，作废放开单据和扣款
 */
@IntegrationTest
class SettleIT {

    private static final List<String> PERMS = List.of("settle:statement:list", "settle:statement:edit", "settle:statement:confirm",
            "settle:deduction:list", "settle:deduction:edit", "inventory:doc:list", "inventory:doc:audit", "data:all");

    @Autowired
    private StatementService statementService;
    @Autowired
    private DeductionService deductionService;
    @Autowired
    private InvDocService invDocService;
    @Autowired
    private ReferenceService referenceService;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FileService fileService;
    @Autowired
    private AiModelService aiModelService;
    @Autowired
    private AiSwitchService aiSwitchService;
    @Autowired
    private JsonMapper jsonMapper;

    @AfterEach
    void logout() {
        TestIdentity.clear();
    }

    @Test
    void cleanupKeepsOcrOriginalsEvenWhenResumingDeletion() throws Exception {
        Fixture f = fixture();
        LocalDate today = LocalDate.now();
        purchaseDoc(f, "PURCHASE_IN", "RKO" + f.tag, today, null, new String[][]{{"1", "20", "20"}});
        long statement = statementService.create(new StatementCreateReq(f.company, f.supplier, today, today, null)).id();
        String tenant = "ocr-" + f.tag;
        String base = "/files/" + tenant + "/";
        UploadStore store = mock(UploadStore.class);
        JdbcUploadCatalog catalog = new JdbcUploadCatalog(jdbc, new DeploymentNamespace(tenant), store);
        for (String name : List.of("对账", "BOM", "待续删", "孤儿", "未删完")) {
            jdbc.update("""
                    INSERT INTO sys_upload_file(file_url, tenant_key, status, touched_at)
                    VALUES (?, ?, ?, clock_timestamp() - interval '25 hours')
                    """, base + name, tenant, name.equals("待续删") || name.equals("未删完") ? "DELETING" : "READY");
        }
        jdbc.update("""
                INSERT INTO stl_ocr_task(statement_id, files, pages, model, status)
                VALUES (?, jsonb_build_array(jsonb_build_object('url', ?, 'name', '原件'), jsonb_build_object('url', ?)), 2, '测试', 'DONE')
                """, statement, base + "对账", base + "待续删");
        jdbc.update("""
                INSERT INTO tp_ocr_task(pack_id, files, pages, model, status)
                SELECT id, jsonb_build_array(jsonb_build_object('url', ?, 'size', 10)), 1, '测试', 'FAILED'
                FROM tp_tech_pack WHERE style_id=?
                """, base + "BOM", f.style);

        catalog.runUntil(() -> false);
        catalog.runUntil(() -> false);

        verify(store).delete(new UploadStore.Slot(base + "孤儿", null));
        verify(store).delete(new UploadStore.Slot(base + "未删完", null));
        verifyNoMoreInteractions(store);
        assertThat(jdbc.queryForList("SELECT file_url FROM sys_upload_file WHERE tenant_key=? AND status='READY'",
                String.class, tenant)).containsExactlyInAnyOrder(base + "对账", base + "BOM");
        assertThat(jdbc.queryForObject("SELECT status FROM sys_upload_file WHERE file_url=?", String.class, base + "待续删"))
                .isEqualTo("DELETING");
    }

    /** 列表返回当前乐观锁版本，可以直接用于发送、撤回这些批量动作 */
    @Test
    void statementList_returnsCurrentVersionAfterActions() {
        Fixture f = fixture();
        LocalDate today = LocalDate.now();
        purchaseDoc(f, "PURCHASE_IN", "RKV" + f.tag, today, null, new String[][]{{"10", "20", "200"}});
        StatementCreatedVO created = statementService.create(new StatementCreateReq(f.company, f.supplier, today, today, null));
        StatementQuery query = new StatementQuery();
        query.setCompanyId(f.company);
        StatementRowVO draft = statementService.page(query).getList().getFirst();
        assertThat(draft.getVersion()).isEqualTo(created.version()).isZero();

        statementService.act(created.id(), "send", new DocActionReq(draft.getVersion(), null));

        StatementRowVO sent = statementService.page(query).getList().getFirst();
        assertThat(sent.getStatus()).isEqualTo(StatementStatus.SENT);
        assertThat(sent.getVersion()).isEqualTo(1);
        statementService.act(created.id(), "withdraw", new DocActionReq(sent.getVersion(), null));
        assertThat(statementService.page(query).getList()).singleElement().satisfies(row -> {
            assertThat(row.getStatus()).isEqualTo(StatementStatus.DRAFT);
            assertThat(row.getVersion()).isEqualTo(2);
        });
    }

    /**
     * 上个月：面料厂入库 RK（两行：10 米 × 20、5 米 × 30，送货单号 SH…）、退货 2 米 × 20；加工厂回货 100 件（次品 2）× 38，扣款 100。
     * 待对账两组 → 生成两张 → 再生成报"没有要对的单据" → 入库单反审核 1005、扣款不能改 →
     * 传面料厂的 Excel：送货单那张多算 10 元（不一致）、退货一致、多一张对方有的 → 不写说明确认被拦 → 写了能确认 →
     * 加工厂那张移出扣款（扣款又能改）、导出再传回来全部一致、作废 → 回货单的引用没了、又回到待对账
     */
    @Test
    void generateCompareConfirmVoid() throws Exception {
        Fixture f = fixture();
        LocalDate from = LocalDate.now().withDayOfMonth(1).minusMonths(1);
        LocalDate to = from.plusMonths(1).minusDays(1);
        String s = f.tag;
        long in = purchaseDoc(f, "PURCHASE_IN", "RK" + s, from.plusDays(4), "SH" + s,
                new String[][]{{"10", "20", "200"}, {"5", "30", "150"}});
        long ret = purchaseDoc(f, "PURCHASE_RETURN", "TH" + s, from.plusDays(19), null, new String[][]{{"2", "20", "40"}});
        purchaseDoc(f, "PURCHASE_IN", "RKN" + s, LocalDate.now(), null, new String[][]{{"1", "20", "20"}});   // 这个月的，不进
        long receipt = receipt(f, "HH" + s, from.plusDays(14), 100, 2, "38");
        long deduction = deductionService.create(new DeductionReq(null, f.company, f.factory, from.plusDays(24), new BigDecimal("100"),
                "延期 2 天", "JG" + s));

        List<PendingStatementRow> pending = statementService.pending(pendingQuery(f)).getList();
        assertThat(pending).filteredOn(p -> p.getCompanyId() == f.company && p.getPeriodStart().equals(from))
                .extracting(PendingStatementRow::getPartnerId, PendingStatementRow::getDocCount, r -> n(r.getAmount()))
                .containsExactlyInAnyOrder(tuple(f.supplier, 2, "310"), tuple(f.factory, 2, "3624"));

        // 生成：面料厂 3 行（退货负数），加工厂 2 行（回货 3800 扣 76，扣款 100）
        StatementCreatedVO sup = statementService.create(new StatementCreateReq(f.company, f.supplier, from, to, null));
        StatementCreatedVO fac = statementService.create(new StatementCreateReq(f.company, f.factory, from, to, "十月加工费"));
        StatementDetailVO d = statementService.detail(sup.id());
        assertThat(d.getItems()).extracting(StatementItemVO::getSourceType, StatementItemVO::getUnit, i -> n(i.getQty()),
                        i -> n(i.getAmount()), StatementItemVO::getDeliveryNo)
                .containsExactly(tuple(StatementSourceType.PURCHASE_IN, "METER", "10", "200", "SH" + s),
                        tuple(StatementSourceType.PURCHASE_IN, "METER", "5", "150", "SH" + s),
                        tuple(StatementSourceType.PURCHASE_RETURN, "METER", "-2", "-40", null));
        assertThat(d.getPayableAmount()).isEqualByComparingTo("310");
        assertThat(d.getActions()).contains("send", "compare", "void");
        StatementDetailVO fd = statementService.detail(fac.id());
        assertThat(fd.getItems()).extracting(StatementItemVO::getSourceType, StatementItemVO::getParentId,
                        i -> n(i.getAmount()), i -> n(i.getDeductAmount()))
                .containsExactly(tuple(StatementSourceType.PRODUCTION_RECEIPT, f.prdOrder, "3800", "76"),
                        tuple(StatementSourceType.DEDUCTION, null, "0", "100"));
        assertThat(fd.getPayableAmount()).isEqualByComparingTo("3624");
        assertThatThrownBy(() -> statementService.create(new StatementCreateReq(f.company, f.supplier, from, to, null)))
                .hasMessageContaining("没有要对的单据");

        // 锁单据：入库单反审核 1005（列出对账单）、扣款不能改
        assertThat(referenceService.referrers(BizType.INV_DOC, in)).extracting(DocRef::no).containsExactly(sup.no());
        assertThat(referenceService.referrers(BizType.PRODUCTION_RECEIPT, receipt)).extracting(DocRef::no).containsExactly(fac.no());
        int inVersion = jdbc.queryForObject("SELECT version FROM inv_doc WHERE id = ?", Integer.class, in);
        assertThatThrownBy(() -> invDocService.act(in, "unaudit", new DocActionReq(inVersion, null)))
                .isInstanceOf(BizException.class).extracting(e -> ((BizException) e).getCode()).isEqualTo(ErrorCodes.HAS_DOWNSTREAM);
        assertThat(jdbc.queryForObject("SELECT status FROM inv_doc WHERE id = ?", String.class, in)).isEqualTo("APPROVED");
        assertThatThrownBy(() -> deductionService.update(deduction, new DeductionReq(0, f.company, f.factory, from.plusDays(24),
                new BigDecimal("80"), "延期 2 天", null))).hasMessageContaining("已经进了对账单 " + fac.no());

        // 比对面料厂的 Excel
        byte[] theirs = sheet(new Object[][]{
                {"送货日期", "送货单号", "品名", "数量", "单价", "金额（元）"},
                {from.plusDays(4).toString(), "SH" + s, "面料", 10, 20, 200},
                {from.plusDays(4).toString(), "SH" + s, "面料", 5, 32, 160},
                {from.plusDays(19).toString(), "TH" + s, "面料 退货", 2, 20, 40},
                {from.plusDays(22).toString(), "SHX" + s, "面料", 3, 20, 60},
                {"合计", null, null, null, null, 360}});
        CompareResult c = statementService.compare(sup.id(), d.getVersion(), new MockMultipartFile("file", "对方10月.xlsx", null, theirs));
        assertThat(c.rows()).extracting(CompareResult.Row::outcome, r -> n(r.diffAmount()))
                .containsExactly(tuple(CompareResult.Outcome.DIFF, "10"), tuple(CompareResult.Outcome.MATCH, "0"),
                        tuple(CompareResult.Outcome.THEIRS_ONLY, "60"));
        CompareResult repeated = statementService.compare(sup.id(), statementService.detail(sup.id()).getVersion(),
                new MockMultipartFile("file", "对方10月.xlsx", null, theirs));
        assertThat(repeated.rows()).extracting(CompareResult.Row::key)
                .doesNotContainAnyElementsOf(c.rows().stream().map(CompareResult.Row::key).toList())
                .allMatch(k -> k.matches("[0-9a-z]+-[0-9]+"));
        int currentVersion = statementService.detail(sup.id()).getVersion();
        assertThatThrownBy(() -> statementService.saveNotes(sup.id(), new CompareNotesReq(currentVersion,
                List.of(new CompareNotesReq.Note(c.rows().getFirst().key(), "旧草稿")))))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(1002));
        assertThat(statementService.detail(sup.id()).getVersion()).isEqualTo(currentVersion);
        d = statementService.detail(sup.id());
        assertThat(d.getTheirAmount()).isEqualByComparingTo("380");
        assertThat(d.getDiffCount()).isEqualTo(2);
        assertThat(d.getCompare().rows()).hasSize(3);
        assertThat(statementService.theirFiles(sup.id())).extracting(a -> a.name()).containsExactly("对方10月.xlsx");

        statementService.act(sup.id(), "send", new DocActionReq(d.getVersion(), null));
        int sentVersion = statementService.detail(sup.id()).getVersion();
        assertThatThrownBy(() -> statementService.act(sup.id(), "confirm", new DocActionReq(sentVersion, null)))
                .hasMessageContaining("还有 2 处差异没写说明");
        int noted = statementService.saveNotes(sup.id(), new CompareNotesReq(sentVersion, List.of(
                new CompareNotesReq.Note(repeated.rows().get(0).key(), "对方单价写错，按 30 算"), new CompareNotesReq.Note(repeated.rows().get(2).key(), "对方 11 月的货，下月对"))));
        statementService.act(sup.id(), "confirm", new DocActionReq(noted, "电话对过"));
        d = statementService.detail(sup.id());
        assertThat(d.getStatus()).isEqualTo(StatementStatus.CONFIRMED);
        assertThat(d.getConfirmNote()).isEqualTo("电话对过");
        assertThat(d.getActions()).isEmpty();

        // 加工厂：移出扣款 → 扣款又能改；导出再传回来全部一致；作废 → 回货单放开
        StatementDetailVO fd2 = statementService.detail(fac.id());
        long dedItem = fd2.getItems().get(1).getId();
        int v = statementService.removeItems(fac.id(), new StatementItemsReq(fd2.getVersion(), List.of(dedItem)));
        assertThat(deductionService.update(deduction, new DeductionReq(0, f.company, f.factory, from.plusDays(24), new BigDecimal("80"),
                "延期 2 天", null))).isEqualTo(1);
        assertThat(statementService.detail(fac.id()).getPayableAmount()).isEqualByComparingTo("3724");
        CompareResult round = statementService.compare(fac.id(), v,
                new MockMultipartFile("file", "导出.xlsx", null, statementService.export(fac.id())));
        assertThat(round.rows()).extracting(CompareResult.Row::outcome).containsOnly(CompareResult.Outcome.MATCH);
        assertThat(round.diff()).isEqualByComparingTo("0");
        statementService.act(fac.id(), "void", new DocActionReq(v + 1, "重开"));
        assertThat(referenceService.referrers(BizType.PRODUCTION_RECEIPT, receipt)).isEmpty();
        assertThat(statementService.pending(pendingQuery(f)).getList())
                .filteredOn(p -> p.getCompanyId() == f.company && p.getPartnerId() == f.factory && p.getPeriodStart().equals(from))
                .extracting(PendingStatementRow::getDocCount).containsExactly(2);
        assertThat(ret).isPositive();
    }

    /**
     * 照片识别（RFC 022 §4、§7）在真库上：AI 功能关着报 1000 → 打开了、没配识别的模型报 1000 → 管理后台配好（Key 加密存，
     * 和助手共用一行）→ AI 功能一关就不能识别 → 识别一张照片（本机假的看图模型，
     * 认错了一格）→ 人改回来再比，全部一致、原件挂成附件、识别记成"已比对"、改了 1 格 → 管理后台列表看得到用量 →
     * 模型报错：记一条失败的
     */
    @Test
    void recognizePhoto_compareCheckedTable() throws Exception {
        Fixture f = fixture();
        LocalDate from = LocalDate.now().withDayOfMonth(1).minusMonths(1);
        LocalDate to = from.plusMonths(1).minusDays(1);
        String s = f.tag;
        purchaseDoc(f, "PURCHASE_IN", "RK" + s, from.plusDays(4), "SH" + s, new String[][]{{"10", "20", "200"}, {"5", "30", "150"}});
        purchaseDoc(f, "PURCHASE_RETURN", "TH" + s, from.plusDays(19), null, new String[][]{{"2", "20", "40"}});
        StatementCreatedVO sup = statementService.create(new StatementCreateReq(f.company, f.supplier, from, to, null));

        String table = jsonMapper.writeValueAsString(java.util.Map.of("rows", List.of(
                List.of("送货日期", "送货单号", "品名", "数量", "单价", "金额"),
                List.of(from.plusDays(4).toString(), "SH" + s, "面料", "10", "20", "200"),
                List.of(from.plusDays(4).toString(), "SH" + s, "面料", "5", "30", "105"),
                List.of(from.plusDays(19).toString(), "TH" + s, "面料 退货", "2", "20", "40"),
                List.of("合计", "", "", "", "", "265")), "unclear", List.of("第 3 行金额：可能是 105 或 150")));
        String reply = jsonMapper.writeValueAsString(java.util.Map.of("choices", List.of(java.util.Map.of("message",
                java.util.Map.of("content", table))), "usage", java.util.Map.of("prompt_tokens", 900, "completion_tokens", 120)));
        java.util.concurrent.atomic.AtomicReference<String> auth = new java.util.concurrent.atomic.AtomicReference<>();
        int[] status = {200};
        com.sun.net.httpserver.HttpServer fake = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        fake.createContext("/v1/chat/completions", ex -> {
            auth.set(ex.getRequestHeaders().getFirst("Authorization"));
            ex.getRequestBody().readAllBytes();
            byte[] b = (status[0] == 200 ? reply : "{\"error\":{\"message\":\"UPSTREAM-MARK-6dc624\"}}")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status[0], b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        fake.start();
        try {
            StatementDetailVO d = statementService.detail(sup.id());
            assertThat(d.isRecognizable()).isFalse();
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(60, 40, java.awt.image.BufferedImage.TYPE_INT_RGB);
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            javax.imageio.ImageIO.write(img, "png", png);
            FileVO photo = fileService.save("对方10月.png", png.toByteArray());
            AttachmentReq att = new AttachmentReq();
            att.setUrl(photo.url());
            att.setName(photo.name());
            att.setSize(photo.size());
            RecognizeReq req = new RecognizeReq(d.getVersion(), List.of(att));
            assertThatThrownBy(() -> statementService.recognize(sup.id(), req)).hasMessageContaining("AI 功能关着");
            aiSwitchService.set(true, f.user);
            assertThatThrownBy(() -> statementService.recognize(sup.id(), req)).hasMessageContaining("识别用的模型还没配");

            aiModelService.save(new AiModelReq("http://127.0.0.1:" + fake.getAddress().getPort() + "/v1/", "sk-it-123456", "qwen-plus",
                    "qwen-vl-max"), f.user);
            assertThat(jdbc.queryForObject("SELECT secret FROM sys_integration WHERE code = 'AI'", String.class))
                    .startsWith("v1:").doesNotContain("sk-it");
            assertThat(aiModelService.assistant()).get().satisfies(a -> {
                assertThat(a.apiKey()).isEqualTo("sk-it-123456");
                assertThat(a.model()).isEqualTo("qwen-plus");
            });
            assertThat(statementService.detail(sup.id()).isRecognizable()).isTrue();
            aiSwitchService.set(false, f.user);
            assertThat(statementService.detail(sup.id()).isRecognizable()).isFalse();
            aiSwitchService.set(true, f.user);

            OcrTaskVO task = statementService.recognize(sup.id(), req);
            assertThat(auth.get()).isEqualTo("Bearer sk-it-123456");
            assertThat(task.rows()).hasSize(5);
            assertThat(task.unclear()).containsExactly("第 3 行金额：可能是 105 或 150");
            assertThat(task.files()).singleElement().satisfies(file -> assertThat(file.url()).contains("?e="));

            // 人对着照片把认错的 105 改成 150，再比
            List<List<String>> fixed = new ArrayList<>(task.rows());
            List<String> third = new ArrayList<>(fixed.get(2));
            third.set(5, "150");
            fixed.set(2, third);
            CompareResult c = statementService.compareTable(sup.id(), new CompareTableReq(d.getVersion(), task.id(), fixed));
            assertThat(c.rows()).extracting(CompareResult.Row::outcome).containsOnly(CompareResult.Outcome.MATCH);
            assertThat(c.diff()).isEqualByComparingTo("0");
            assertThat(c.fileName()).isEqualTo("识别：对方10月.png");
            assertThat(statementService.theirFiles(sup.id())).extracting(a -> a.name()).containsExactly("对方10月.png");
            java.util.Map<String, Object> saved = jdbc.queryForMap("SELECT status, edited_cells, confirmed -> 'rows' -> 2 ->> 5 AS fixed, "
                    + "result -> 'rows' -> 2 ->> 5 AS raw FROM stl_ocr_task WHERE id = ?", task.id());
            assertThat(saved).containsEntry("status", "COMPARED").containsEntry("edited_cells", 1)
                    .containsEntry("fixed", "150").containsEntry("raw", "105");
            assertThat(statementService.ocrTasks(new PageQuery()).getList()).filteredOn(r -> r.kind().equals("STATEMENT") && r.id() == task.id()).singleElement()
                    .satisfies(r -> {
                        assertThat(r.kind()).isEqualTo("STATEMENT");
                        assertThat(r.styleId()).isNull();
                        assertThat(r.styleCode()).isNull();
                        assertThat(r.techPackId()).isNull();
                        assertThat(r.statementNo()).isEqualTo(sup.no());
                        assertThat(r.partnerName()).isNotBlank();
                        assertThat(r.inputTokens()).isEqualTo(900);
                        assertThat(r.editedCells()).isEqualTo(1);
                    });

            // 模型报错：记一条失败的，报 1000 说原因
            status[0] = 401;
            int v = statementService.detail(sup.id()).getVersion();
            assertThatThrownBy(() -> statementService.recognize(sup.id(), new RecognizeReq(v, List.of(att))))
                    .isInstanceOf(BizException.class).hasMessageContaining("识别失败").hasMessageContaining("Key 不对").hasMessageNotContaining("UPSTREAM-MARK-6dc624");
            assertThat(jdbc.queryForObject("SELECT error FROM stl_ocr_task WHERE statement_id = ? AND status = 'FAILED'",
                    String.class, sup.id())).contains("Key 不对").doesNotContain("UPSTREAM-MARK-6dc624");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM stl_ocr_task WHERE statement_id = ? AND status = 'FAILED'",
                    Integer.class, sup.id())).isEqualTo(1);
        } finally {
            aiModelService.clear();
            aiSwitchService.set(false, f.user);
            fake.stop(0);
        }
    }

    /**
     * 品类线（agy 复查 T-adeaba #1）：对账单是整家的账，这家做的线我都能看才看得到、能生成（数组 &lt;@ 我的线）；
     * 扣款登记和供应商一样，有交集就行（&amp;&amp;）。面料厂只做服装，加工厂做服装 + 鞋类
     */
    @Test
    void lineScope_wholeSupplierOnly() {
        Fixture f = fixture();
        LocalDate from = LocalDate.now().withDayOfMonth(1).minusMonths(1);
        LocalDate to = from.plusMonths(1).minusDays(1);
        jdbc.update("UPDATE sup_supplier SET product_lines = '{APPAREL}' WHERE id = ?", f.supplier);
        jdbc.update("UPDATE sup_supplier SET product_lines = '{APPAREL,FOOTWEAR}' WHERE id = ?", f.factory);
        purchaseDoc(f, "PURCHASE_IN", "RK" + f.tag, from.plusDays(4), null, new String[][]{{"10", "20", "200"}});
        receipt(f, "HH" + f.tag, from.plusDays(14), 100, 0, "38");
        StatementQuery mine = new StatementQuery();
        mine.setCompanyId(f.company);

        // 只看服装的：面料厂能对；加工厂还做鞋类，待对账里没有，生成报 1000 说清楚
        TestIdentity.login(f.user, withLine("APPAREL"));
        PendingMonthQuery months = new PendingMonthQuery();
        months.setCompanyId(f.company);
        assertThat(statementService.pendingMonths(months)).containsExactly(new PendingMonth(YearMonth.from(from).toString(), 1));
        assertThat(statementService.pending(pendingQuery(f)).getList()).filteredOn(p -> p.getCompanyId() == f.company)
                .extracting(PendingStatementRow::getPartnerId).containsExactly(f.supplier);
        assertThatThrownBy(() -> statementService.create(new StatementCreateReq(f.company, f.factory, from, to, null)))
                .isInstanceOf(BizException.class).hasMessageContaining("还做鞋类");
        StatementCreatedVO sup = statementService.create(new StatementCreateReq(f.company, f.supplier, from, to, null));
        assertThat(statementService.page(mine).getList()).extracting(StatementRowVO::getId).containsExactly(sup.id());

        // 只看鞋类的：只做服装的面料厂的对账单列表里没有、详情 404，也不能给它登记扣款；加工厂有鞋类，扣款能登记、能看
        TestIdentity.login(f.user, withLine("FOOTWEAR"));
        assertThat(statementService.page(mine).getList()).isEmpty();
        assertThatThrownBy(() -> statementService.detail(sup.id()))
                .isInstanceOf(BizException.class).extracting(e -> ((BizException) e).getCode()).isEqualTo(404);
        assertThatThrownBy(() -> deductionService.create(new DeductionReq(null, f.company, f.supplier, from.plusDays(3), BigDecimal.TEN, "延期", null)))
                .isInstanceOf(BizException.class).extracting(e -> ((BizException) e).getCode()).isEqualTo(404);
        Long ded = deductionService.create(new DeductionReq(null, f.company, f.factory, from.plusDays(3), BigDecimal.TEN, "延期", null));
        DeductionQuery dq = new DeductionQuery();
        dq.setCompanyId(f.company);
        assertThat(deductionService.page(dq).getList()).extracting(DeductionRowVO::getId).containsExactly(ded);
        // 加工厂还做服装，鞋类的人也对不了它的账
        assertThat(statementService.pending(pendingQuery(f)).getList()).filteredOn(p -> p.getCompanyId() == f.company).isEmpty();
        assertThat(statementService.pendingMonths(months)).isEmpty();
    }

    private static PendingStatementQuery pendingQuery(Fixture fixture) {
        PendingStatementQuery query = new PendingStatementQuery();
        query.setCompanyId(fixture.company);
        return query;
    }

    @Test
    void pendingAcrossFiveHundredGroupsAndMonths() {
        Fixture fixture = fixture();
        LocalDate november = LocalDate.of(2026, 11, 1);
        LocalDate october = november.minusMonths(1);
        String prefix = "ITP" + fixture.tag;
        jdbc.update("""
                WITH partners AS (
                    INSERT INTO sup_supplier (code, name, short_name, status)
                    SELECT ? || lpad(seq::text, 3, '0'), '分页供应商' || seq, '分页' || seq, 'ACTIVE'
                    FROM generate_series(1, 499) seq RETURNING id
                )
                INSERT INTO stl_deduction(company_id, partner_id, biz_date, amount, reason)
                SELECT ?, id, ?, 1, '延期' FROM partners
                """, prefix, fixture.company, november);
        PendingMonthQuery months = new PendingMonthQuery();
        months.setCompanyId(fixture.company);
        try {
            assertPendingPages(fixture, 499);
            assertThat(statementService.pendingMonths(months)).containsExactly(new PendingMonth("2026-11", 499));
            purchaseDoc(fixture, "PURCHASE_IN", "RKN" + fixture.tag, november, null, new String[][]{{"1", "10", "10"}});
            assertPendingPages(fixture, 500);
            assertThat(statementService.pendingMonths(months)).containsExactly(new PendingMonth("2026-11", 500));
            purchaseDoc(fixture, "PURCHASE_IN", "RKO" + fixture.tag, october, null,
                    new String[][]{{"2", "10", "20"}, {"1", "12", "12"}});
            assertPendingPages(fixture, 501);
            assertThat(statementService.pendingMonths(months)).containsExactly(new PendingMonth("2026-11", 500), new PendingMonth("2026-10", 1));
            months.setPartnerId(fixture.supplier);
            assertThat(statementService.pendingMonths(months)).containsExactly(new PendingMonth("2026-11", 1), new PendingMonth("2026-10", 1));
            PendingStatementQuery query = pendingQuery(fixture);
            query.setMonth("2026-10");
            var older = statementService.pending(query);
            assertThat(older.getTotal()).isOne();
            assertThat(older.getList()).singleElement().satisfies(row -> {
                assertThat(row.getMonth()).isEqualTo("2026-10");
                assertThat(row.getPartnerId()).isEqualTo(fixture.supplier);
                assertThat(row.getDocCount()).isOne();
                assertThat(row.getAmount()).isEqualByComparingTo("32");
            });
            var request = new StatementCreateReq(fixture.company, fixture.supplier, october, november.minusDays(1), null);
            assertThat(statementService.create(request).added()).isEqualTo(2);
            assertThatThrownBy(() -> statementService.create(request)).isInstanceOfSatisfying(BizException.class,
                    failure -> assertThat(failure.getCode()).isEqualTo(1000));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM stl_statement WHERE company_id=?", Integer.class, fixture.company)).isOne();
            assertThat(statementService.pending(query).getTotal()).isZero();
            assertThat(statementService.pendingMonths(months)).containsExactly(new PendingMonth("2026-11", 1));
        } finally {
            jdbc.update("DELETE FROM stl_deduction WHERE company_id=?", fixture.company);
            jdbc.update("DELETE FROM sup_supplier WHERE code LIKE ?", prefix + "%");
        }
    }

    private void assertPendingPages(Fixture fixture, int groups) {
        PendingStatementQuery query = pendingQuery(fixture);
        query.setSize(125);
        List<PendingStatementRow> rows = new ArrayList<>();
        for (int page = 1; page <= Math.ceilDiv(groups, 125); page++) {
            query.setPage(page);
            var result = statementService.pending(query);
            assertThat(result.getTotal()).isEqualTo(groups);
            assertThat(result.getList()).hasSize(Math.min(125, groups - rows.size()));
            rows.addAll(result.getList());
        }
        assertThat(rows).hasSize(groups).extracting(PendingStatementRow::getPartnerId, PendingStatementRow::getMonth)
                .doesNotHaveDuplicates();
        assertThat(rows.subList(0, Math.min(groups, 500))).extracting(PendingStatementRow::getPartnerCode).isSorted();
        if (groups == 501) {
            assertThat(rows.getLast().getMonth()).isEqualTo("2026-10");
        }
    }

    private static List<String> withLine(String line) {
        List<String> perms = new ArrayList<>(PERMS);
        perms.add("line:" + line);
        return perms;
    }

    /** 两个人同时生成同一家同一个月的：只有一张成功，另一个报 1002（唯一索引兜底）或者"没有要对的单据" */
    @Test
    void concurrentCreate_onlyOneWins() throws Exception {
        Fixture f = fixture();
        LocalDate from = LocalDate.now().withDayOfMonth(1).minusMonths(1);
        LocalDate to = from.plusMonths(1).minusDays(1);
        purchaseDoc(f, "PURCHASE_IN", "RKC" + f.tag, from.plusDays(3), null, new String[][]{{"1", "10", "10"}});
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                Callable<String> task = () -> {
                    TestIdentity.login(f.user, PERMS);
                    go.await();
                    try {
                        return statementService.create(new StatementCreateReq(f.company, f.supplier, from, to, null)).no();
                    } catch (BizException e) {
                        return "ERR";
                    } finally {
                        TestIdentity.clear();
                    }
                };
                results.add(pool.submit(task));
            }
            go.countDown();
            List<String> out = new ArrayList<>();
            for (Future<String> r : results) {
                out.add(r.get());
            }
            assertThat(out).filteredOn(x -> !x.equals("ERR")).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM stl_statement_item i JOIN stl_statement s ON s.id = i.statement_id
                WHERE s.partner_id = ? AND i.active""", Integer.class, f.supplier)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 数据

    record Fixture(String tag, long company, long user, long supplier, long factory, long warehouse, long materialSku, long style,
                   long styleSku, long prdOrder, long prdOrderItem) {
    }

    /** 主体、用户、面料供应商、加工厂、物料仓、一种物料、一个款（一个 SKU）、一张已审核的外发加工单（单价 38） */
    private Fixture fixture() {
        String s = String.valueOf(ThreadLocalRandom.current().nextInt(100_000, 1_000_000));
        long company = jdbc.queryForObject("INSERT INTO bas_company (code, name, short_name) VALUES (?, ?, ?) RETURNING id",
                Long.class, "S" + s.substring(1), "IT 对账主体" + s, "IT 对账主体" + s);
        long user = jdbc.queryForObject(
                "INSERT INTO sys_user (username, password, nickname, default_company_id) VALUES (?, 'x', ?, ?) RETURNING id",
                Long.class, "it-stl-" + s, "IT 对账" + s, company);
        long supplier = jdbc.queryForObject("""
                INSERT INTO sup_supplier (code, name, short_name, status, settle_method, tax_pct)
                VALUES (?, ?, ?, 'ACTIVE', 'MONTHLY', 13) RETURNING id""", Long.class, "ITSS" + s, "IT 对账面料" + s + "厂", "IT 对账面料" + s);
        long factory = jdbc.queryForObject("""
                INSERT INTO sup_supplier (code, name, short_name, status, settle_method, tax_pct)
                VALUES (?, ?, ?, 'ACTIVE', 'MONTHLY', 3) RETURNING id""", Long.class, "ITSF" + s, "IT 对账制衣" + s + "厂", "IT 对账制衣" + s);
        long warehouse = jdbc.queryForObject("INSERT INTO bas_warehouse (code, name, type) VALUES (?, ?, 'MATERIAL') RETURNING id",
                Long.class, "ITSW" + s, "IT 对账仓" + s);
        long materialCategory = jdbc.queryForObject(
                "INSERT INTO bas_material_category (name, level) VALUES (?, 1) RETURNING id", Long.class, "IT 对账物料" + s);
        long material = jdbc.queryForObject("""
                INSERT INTO bas_material (code, name, category_id, material_type, stock_unit, purchase_unit, reserve_pct)
                VALUES (?, 'IT 对账面料', ?, 'FABRIC', 'METER', 'METER', 0) RETURNING id""", Long.class, "ITSM" + s, materialCategory);
        long color = TestColors.insert(jdbc, "IT 对账色" + s);
        long materialSku = jdbc.queryForObject("INSERT INTO bas_material_sku (material_id, code, color_id) VALUES (?, ?, ?) RETURNING id",
                Long.class, material, "ITSM" + s + "-A", color);
        long sizeGroup = jdbc.queryForObject("INSERT INTO bas_size_group (name, base_size) VALUES (?, 'M') RETURNING id",
                Long.class, "IT 对账尺码" + s);
        jdbc.update("INSERT INTO bas_size_group_item (size_group_id, seq, size_code) VALUES (?, 1, 'M')", sizeGroup);
        long category = jdbc.queryForObject("INSERT INTO bas_category (name, level) VALUES (?, 1) RETURNING id", Long.class, "IT 对账品类" + s);
        long style = jdbc.queryForObject("""
                INSERT INTO sty_style (code, name, style_class, brand, category_id, year, season, source, size_group_id, status)
                VALUES (?, 'IT 对账款', 'FS', 'IT', ?, 2026, 'AUTUMN', 'OWN', ?, 'ENABLED') RETURNING id""",
                Long.class, "ITST" + s, category, sizeGroup);
        long styleSku = jdbc.queryForObject("INSERT INTO sty_style_sku (style_id, code, color_id, size_code) VALUES (?, ?, ?, 'M') RETURNING id",
                Long.class, style, "ITST" + s + "-A-M", color);
        long order = jdbc.queryForObject("""
                INSERT INTO ord_order (no, company_id, order_type, order_date, required_date, sales_id, merch_id, status)
                VALUES (?, ?, 'STOCK', current_date, current_date + 60, ?, ?, 'APPROVED') RETURNING id""",
                Long.class, "DDIT" + s, company, user, user);
        long orderItem = jdbc.queryForObject("""
                INSERT INTO ord_order_item (order_id, seq, style_id, style_sku_id, qty) VALUES (?, 1, ?, ?, 100) RETURNING id""",
                Long.class, order, style, styleSku);
        long pack = jdbc.queryForObject(
                "INSERT INTO tp_tech_pack (style_id, stage, version, status) VALUES (?, 'PROD', 1, 'EFFECTIVE') RETURNING id", Long.class, style);
        long prd = jdbc.queryForObject("""
                INSERT INTO prd_order (no, company_id, kind, factory_id, process_mode, order_id, style_id, tech_pack_id, order_date, due_date,
                                       unit_price, tax_pct, merch_id, settle_method, status)
                VALUES (?, ?, 'OUTSOURCE', ?, 'CMT', ?, ?, ?, current_date - 60, current_date + 30, 38, 3, ?, 'MONTHLY', 'RUNNING')
                RETURNING id""", Long.class, "JGIT" + s, company, factory, order, style, pack, user);
        long prdItem = jdbc.queryForObject("""
                INSERT INTO prd_order_item (prd_order_id, seq, order_item_id, style_sku_id, qty) VALUES (?, 1, ?, ?, 100) RETURNING id""",
                Long.class, prd, orderItem, styleSku);
        TestIdentity.grant(jdbc, user, PERMS);
        TestIdentity.login(user, PERMS);
        TestIdentity.company(company);
        return new Fixture(s, company, user, supplier, factory, warehouse, materialSku, style, styleSku, prd, prdItem);
    }

    /** 已审核的采购入库（入库）、采购退货（出库）：lines 每行 {采购数量, 采购单价, 金额} */
    private long purchaseDoc(Fixture f, String type, String no, LocalDate date, String deliveryNo, String[][] lines) {
        boolean in = type.equals("PURCHASE_IN");
        long doc = jdbc.queryForObject("""
                INSERT INTO inv_doc (no, company_id, kind, doc_type, status, source_type, source_no, partner_id, doc_date,
                                     supplier_delivery_no, to_warehouse_id, from_warehouse_id, create_by)
                VALUES (?, ?, ?, ?, 'APPROVED', 'PURCHASE_ORDER', ?, ?, ?, ?, ?, ?, ?) RETURNING id""", Long.class,
                no, f.company, in ? "IN" : "OUT", type, "CGIT" + f.tag, f.supplier, date, deliveryNo,
                in ? f.warehouse : null, in ? null : f.warehouse, f.user);
        for (int i = 0; i < lines.length; i++) {
            BigDecimal qty = new BigDecimal(lines[i][0]);
            jdbc.update("""
                    INSERT INTO inv_doc_item (doc_id, seq, material_sku_id, qty, purchase_unit, purchase_qty, conversion_factor,
                                              purchase_price, price, amount)
                    VALUES (?, ?, ?, ?, 'METER', ?, 1, ?, ?, ?)""", doc, i + 1, f.materialSku, qty, qty,
                    new BigDecimal(lines[i][1]), new BigDecimal(lines[i][1]), new BigDecimal(lines[i][2]));
        }
        return doc;
    }

    /** 已登记的回货单：qty 件，其中 defect 件次品 */
    private long receipt(Fixture f, String no, LocalDate date, int qty, int defect, String unused) {
        long r = jdbc.queryForObject("""
                INSERT INTO prd_receipt (no, company_id, prd_order_id, receipt_date, status) VALUES (?, ?, ?, ?, 'APPROVED') RETURNING id""",
                Long.class, no, f.company, f.prdOrder, date);
        jdbc.update("""
                INSERT INTO prd_receipt_item (receipt_id, seq, prd_order_item_id, style_sku_id, qty, defect_qty) VALUES (?, 1, ?, ?, ?, ?)""",
                r, f.prdOrderItem, f.styleSku, qty, defect);
        return r;
    }

    /** 数比较用：去掉末尾的 0、不写成 3.1E+2 */
    private static String n(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    private static byte[] sheet(Object[][] rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("对账");
            for (int r = 0; r < rows.length; r++) {
                Row row = sh.createRow(r);
                for (int c = 0; c < rows[r].length; c++) {
                    Object v = rows[r][c];
                    if (v instanceof Number n) {
                        row.createCell(c).setCellValue(n.doubleValue());
                    } else if (v != null) {
                        row.createCell(c).setCellValue(v.toString());
                    }
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }
}
