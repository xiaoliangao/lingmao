package com.lingmao.scm.module.purchase.service.impl;

import com.lingmao.scm.IntegrationTest;
import com.lingmao.scm.TestColors;
import com.lingmao.scm.TestIdentity;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.biz.dto.DocRef;
import com.lingmao.scm.module.biz.dto.DocSaved;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.ReferenceService;
import com.lingmao.scm.module.board.dto.PurchaseArrivalQuery;
import com.lingmao.scm.module.board.service.ReportService;
import com.lingmao.scm.module.inventory.dto.InvDocDetailVO;
import com.lingmao.scm.module.inventory.dto.InvDocFromSourceReq;
import com.lingmao.scm.module.inventory.dto.InvDocItemReq;
import com.lingmao.scm.module.inventory.dto.InvDocItemVO;
import com.lingmao.scm.module.inventory.dto.InvDocSaveReq;
import com.lingmao.scm.module.inventory.entity.InvDocType;
import com.lingmao.scm.module.inventory.service.InvDocService;
import com.lingmao.scm.module.order.dto.OrderAuditReq;
import com.lingmao.scm.module.order.dto.OrderCreateReq;
import com.lingmao.scm.module.order.dto.OrderItemReq;
import com.lingmao.scm.module.order.service.OrderService;
import com.lingmao.scm.module.purchase.dto.FromMrpReq;
import com.lingmao.scm.module.purchase.dto.FromReorderReq;
import com.lingmao.scm.module.purchase.dto.MrpCalcDetailVO;
import com.lingmao.scm.module.purchase.dto.MrpCreateReq;
import com.lingmao.scm.module.purchase.dto.MrpItemVO;
import com.lingmao.scm.module.purchase.dto.OrderKittingVO;
import com.lingmao.scm.module.purchase.dto.PendingArrivalQuery;
import com.lingmao.scm.module.purchase.dto.PendingArrivalRowVO;
import com.lingmao.scm.module.purchase.dto.PurchaseCreateReq;
import com.lingmao.scm.module.purchase.dto.PurchaseDetailVO;
import com.lingmao.scm.module.purchase.dto.PurchaseItemReq;
import com.lingmao.scm.module.purchase.dto.PurchaseItemVO;
import com.lingmao.scm.module.purchase.dto.PurchaseQuery;
import com.lingmao.scm.module.purchase.dto.PurchaseSaveReq;
import com.lingmao.scm.module.purchase.dto.ReorderPickItem;
import com.lingmao.scm.module.purchase.dto.ReorderRowVO;
import com.lingmao.scm.module.purchase.dto.SkuSupplyVO;
import com.lingmao.scm.module.purchase.entity.PurchaseType;
import com.lingmao.scm.module.purchase.service.MrpService;
import com.lingmao.scm.module.purchase.service.PurchaseOrderService;
import com.lingmao.scm.module.purchase.service.SupplyService;
import com.lingmao.scm.module.settle.dto.PendingStatementQuery;
import com.lingmao.scm.module.settle.service.StatementService;
import com.lingmao.scm.security.LoginUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 算料采购在真库上（docs/api/03）：XML 里的需求展开、可用量、列表、待到料都要真库才测得出；
 * 锁的顺序、外键（采购行被算料单用着时删不掉）、过账回写也是
 */
@IntegrationTest
class PurchaseIT {

    private static final List<String> PERMS = List.of("order:order:list", "order:order:add", "order:order:submit",
            "order:order:audit", "purchase:mrp:list", "purchase:mrp:add", "purchase:mrp:edit", "purchase:mrp:remove",
            "purchase:order:list", "purchase:order:add", "purchase:order:edit", "purchase:order:remove", "purchase:order:submit",
            "purchase:order:audit", "purchase:order:close", "purchase:order:void", "purchase:order:export", "inventory:doc:add",
            "inventory:doc:audit", "techpack:cost:query", "order:price:query");

    @Autowired
    private MrpService mrpService;
    @Autowired
    private PurchaseOrderService purchaseOrderService;
    @Autowired
    private SupplyService supplyService;
    @Autowired
    private com.lingmao.scm.module.inventory.service.StockService stockService;
    @Autowired
    private OrderService orderService;
    @Autowired
    private InvDocService invDocService;
    @Autowired
    private StatementService statementService;
    @Autowired
    private ReferenceService referenceService;
    @Autowired
    private com.lingmao.scm.module.board.service.ReportService reportService;
    @Autowired
    private com.lingmao.scm.module.board.mapper.DueWarningMapper dueWarningMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @AfterEach
    void logout() {
        TestIdentity.clear();
    }

    private static void loginAs(long userId) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new LoginUser(userId, "jti-it"), null, TestIdentity.withLines(PERMS).stream().map(SimpleGrantedAuthority::new).toList()));
    }

    /**
     * PRD §6.6.1、§6.6.2 验收 1、2 的口径，数换小：订单 100 件 × 1.5 米 = 150 米；物料仓 20 米；
     * 备货单 A 100 米赶得上（扣），备货单 B 50 米赶不上（列出来、不扣）；净需求 30，生成采购单 C。
     * 然后：C 改数量后已转采购跟着变；A 被已确认的算料单用着不能反审核（1005）；A 入库（超收 5% 以上 1004）、到齐；
     * 待到料、齐料、下游单据；重新算料确认后，C 的行挪到新单上，旧单关闭
     */
    @Test
    void mrpConvertAuditReceiveRecalc() {
        Fixture f = fixture(null);
        jdbcTemplate.update("INSERT INTO inv_stock (warehouse_id, material_sku_id, qty) VALUES (?, ?, 20)", f.warehouse, f.sku);
        long orderId = approvedOrder(f, LocalDate.now().plusDays(60));
        long poA = approvedStockPo(f, "100", LocalDate.now().plusDays(3));
        long poB = approvedStockPo(f, "50", LocalDate.now().plusDays(200));

        // "选订单算料"的行带主体：本人范围的采购打不开订单详情，前端靠它建单（走查 T-8a56c5）
        assertThat(mrpService.orderOptions(null, new com.lingmao.scm.common.page.PageQuery()).getList())
                .filteredOn(o -> o.getOrderId() == orderId).singleElement()
                .satisfies(o -> assertThat(o.getCompanyId()).isEqualTo(f.company));
        MrpCreateReq create = new MrpCreateReq();
        create.setOrderIds(List.of(orderId));
        DocSaved calc = mrpService.create(create);
        MrpCalcDetailVO d = mrpService.detail(calc.id());
        // 算料单不存主体，详情按订单的主体给：页面写操作靠它带 X-Company-Id（走查 T-693633，原来是空的、写操作全报 400）
        assertThat(d.getCompanyId()).isEqualTo(f.company);
        assertThat(d.getOrders()).as("自己建的订单打得开").allSatisfy(o -> assertThat(o.canOpen()).isTrue());
        assertThat(d.getNeedDate()).isAfter(LocalDate.now().plusDays(3)).isBefore(LocalDate.now().plusDays(200));
        MrpItemVO row = d.getItems().getFirst();
        assertThat(d.getItems()).hasSize(1);
        assertThat(row.getBlock()).isEqualTo("PURCHASE");
        assertThat(row.getGrossQty()).isEqualByComparingTo("150");
        assertThat(row.getNeedQty()).isEqualByComparingTo("150");
        assertThat(row.getUseStockQty()).isEqualByComparingTo("20");
        assertThat(row.getAvailTransitQty()).isEqualByComparingTo("100");
        assertThat(row.getUseTransitQty()).isEqualByComparingTo("100");
        assertThat(row.getLateTransitQty()).isEqualByComparingTo("50");
        assertThat(row.getNetQty()).isEqualByComparingTo("30");
        assertThat(row.getSuggestQty()).isEqualByComparingTo("30");
        assertThat(row.getRefPrice()).isEqualByComparingTo("20");
        assertThat(row.getSupplierId()).isEqualTo(f.supplier);
        assertThat(row.getTransitUses()).singleElement().satisfies(u -> assertThat(u.qty()).isEqualByComparingTo("100"));
        assertThat(row.getLateTransits()).singleElement().satisfies(l -> assertThat(l.freeQty()).isEqualByComparingTo("50"));

        mrpService.confirm(calc.id(), new DocActionReq(d.getVersion(), null));
        assertThatThrownBy(() -> purchaseOrderService.act(poA, "unaudit", new DocActionReq(purchaseOrderService.detail(poA).getVersion(), null)))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.HAS_DOWNSTREAM));

        // 生成采购单 C：一家供应商一张，带算料行、默认单价
        d = mrpService.detail(calc.id());
        FromMrpReq from = new FromMrpReq();
        from.setCalcId(calc.id());
        from.setItemIds(List.of(row.getId()));
        from.setVersion(d.getVersion());
        List<DocSaved> created = purchaseOrderService.fromMrp(from);
        assertThat(created).hasSize(1);
        long poC = created.getFirst().id();
        PurchaseDetailVO c = purchaseOrderService.detail(poC);
        assertThat(c.getPurchaseType()).isEqualTo("ORDER");
        assertThat(c.getCalcId()).isEqualTo(calc.id());
        assertThat(c.getSettleMethod()).isEqualTo("MONTHLY");
        assertThat(c.getItems()).singleElement().satisfies(i -> {
            assertThat(i.getQty()).isEqualByComparingTo("30");
            assertThat(i.getPrice()).isEqualByComparingTo("20");
            assertThat(i.getCalcItemId()).isEqualTo(row.getId());
            assertThat(i.getOrderNos()).isNotEmpty();
        });
        assertThat(mrpService.detail(calc.id()).getItems().getFirst()).satisfies(i -> {
            assertThat(i.getConvertedQty()).isEqualByComparingTo("30");
            assertThat(i.isCanConvert()).isFalse();
        });

        // C 改成 35：已转采购跟着变；物料不能换、单价改了要写原因
        PurchaseSaveReq save = saveReq(c, "35");
        int version = purchaseOrderService.update(poC, save);
        assertThat(mrpService.detail(calc.id()).getItems().getFirst().getConvertedQty()).isEqualByComparingTo("35");
        purchaseOrderService.act(poC, "submit", new DocActionReq(version, null));
        TestIdentity.asAuditor(jdbcTemplate, () -> purchaseOrderService.act(poC, "audit", new DocActionReq(version + 1, null)));
        assertThat(purchaseOrderService.detail(poC).getStatus()).isEqualTo("APPROVED");

        // 待到料：三行按哪天到排；C 是已确认的算料单生成的，有要料日期
        PendingArrivalQuery pq = new PendingArrivalQuery();
        pq.setSupplierId(f.supplier);
        List<PendingArrivalRowVO> pending = purchaseOrderService.pendingItems(pq).getList();
        assertThat(pending).extracting(PendingArrivalRowVO::getPurchaseOrderId).containsExactly(poA, poC, poB);
        assertThat(pending.get(1)).satisfies(r -> {
            assertThat(r.getPendingQty()).isEqualByComparingTo("35");
            assertThat(r.getCalcNo()).isEqualTo(calc.no());
            assertThat(r.getNeedDate()).isNotNull();
            assertThat(r.getSkuCode()).isEqualTo(f.skuCode);
        });
        assertThat(pending.get(2).getNeedDate()).isNull();
        assertThat(purchaseOrderService.pendingCounts(pq).all()).isEqualTo(3);

        // A 入库：60，再 50 超过 105（溢收 5%）1004，再 45 到齐
        receive(f, poA, "60");
        assertThat(purchaseOrderService.detail(poA).getStatus()).isEqualTo("RUNNING");
        assertThatThrownBy(() -> receive(f, poA, "50"))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.OVER_LIMIT));
        receive(f, poA, "45");
        PurchaseDetailVO a = purchaseOrderService.detail(poA);
        assertThat(a.getStatus()).isEqualTo("DONE");
        assertThat(a.getReceivedQty()).isEqualByComparingTo("105");
        assertThat(a.getStockDocs()).hasSize(2);
        assertThat(referenceService.referrers(BizType.PURCHASE_ORDER, poA)).extracting(DocRef::type)
                .contains(BizType.INV_DOC, BizType.MRP_CALC);

        // A 多收的 5 冲给同组没到齐的 B（RFC 014：B 比 C 先下单）
        assertThat(purchaseOrderService.detail(poB).getItems().getFirst().getOffsetInQty()).isEqualByComparingTo("5");
        assertThat(purchaseOrderService.detail(poB).getItems().getFirst().getPendingQty()).isEqualByComparingTo("45");

        // B 结案、取消结案：按到货算，冲来的 5 算到了，回到部分到货
        int vb = purchaseOrderService.detail(poB).getVersion();
        purchaseOrderService.act(poB, "close", new DocActionReq(vb, null));
        purchaseOrderService.act(poB, "reopen", new DocActionReq(vb + 1, null));
        assertThat(purchaseOrderService.detail(poB).getStatus()).isEqualTo("RUNNING");

        // 齐料、订单的下游、列表、导出
        assertThat(mrpService.kitting(List.of(orderId))).singleElement().satisfies(k -> {
            assertThat(k.status()).isNotEqualTo("NONE");
            assertThat(k.calcIds()).containsExactly(calc.id());
        });
        // 别的品类线的人：这张订单（服装）不回，不报错；不存在的 id 也不回（agy 审查 T-a58245 #1）
        List<String> footwearOnly = new java.util.ArrayList<>(PERMS);
        footwearOnly.add("line:FOOTWEAR");
        TestIdentity.login(f.user, footwearOnly);
        assertThat(mrpService.kitting(List.of(orderId, -1L))).isEmpty();
        loginAs(f.user);
        assertThat(mrpService.kitting(List.of(orderId, -1L))).extracting(OrderKittingVO::orderId).containsExactly(orderId);
        // 别人（本人范围）看这张订单：状态一样，但算料单是 f.user 建的、他打不开，calcIds 空（标签不给跳 404，走查 T-693633）
        assertThat(TestIdentity.asSelfAuditor(jdbcTemplate, false, () -> mrpService.kitting(List.of(orderId)))).singleElement().satisfies(k -> {
            assertThat(k.status()).isNotEqualTo("NONE");
            assertThat(k.calcIds()).isEmpty();
        });
        // 他是这张订单的跟单：算料单列表、详情、齐料标签都看得到（生产跟单看自己订单的算料单，用户 11-22 定）
        jdbcTemplate.update("UPDATE ord_order SET merch_id = ? WHERE id = ?", TestIdentity.auditorOf(jdbcTemplate, f.user), orderId);
        TestIdentity.asSelfAuditor(jdbcTemplate, false, () -> {
            assertThat(mrpService.kitting(List.of(orderId)).getFirst().calcIds()).containsExactly(calc.id());
            assertThat(mrpService.detail(calc.id()).getNo()).isNotBlank();
            assertThat(mrpService.page(new com.lingmao.scm.module.purchase.dto.MrpCalcQuery()).getList())
                    .extracting(com.lingmao.scm.module.purchase.dto.MrpCalcRowVO::getId).contains(calc.id());
            return null;
        });
        assertThat(referenceService.referrers(BizType.ORDER, orderId)).extracting(DocRef::id).contains(calc.id(), poC);
        PurchaseQuery q = new PurchaseQuery();
        q.setSupplierId(f.supplier);
        assertThat(purchaseOrderService.page(q).getList()).hasSize(3)
                .allSatisfy(r -> assertThat(r.getFirstItem().getSkuCode()).isEqualTo(f.skuCode));
        assertThat(purchaseOrderService.export(q)).isNotEmpty();

        // 重新算料：新单确认后旧单关闭（RECALC），C 的行挪到新单的同一个 SKU 上
        DocSaved next = mrpService.recalc(calc.id(), new DocActionReq(mrpService.detail(calc.id()).getVersion(), null));
        MrpCalcDetailVO n = mrpService.detail(next.id());
        assertThat(n.getPrevCalcId()).isEqualTo(calc.id());
        mrpService.confirm(next.id(), new DocActionReq(n.getVersion(), null));
        assertThat(mrpService.detail(calc.id())).satisfies(old -> {
            assertThat(old.getStatus()).isEqualTo("CLOSED");
            assertThat(old.getCloseReason()).isEqualTo("RECALC");
        });
        long newItem = mrpService.detail(next.id()).getItems().getFirst().getId();
        assertThat(purchaseOrderService.detail(poC).getItems().getFirst().getCalcItemId()).isEqualTo(newItem);
        assertThat(mrpService.detail(next.id()).getItems().getFirst().getConvertedQty()).isEqualByComparingTo("35");
    }

    /**
     * RFC010 §4.3 / 审查 L3：两单各需 150，共用一条 300 的在途。先建的 B 草稿在 A 确认后必须重算，
     * 所以 calc.id 是 B 在先、use.id 是 A 在先；到货 200 分为 A150/B50，退 100 后为 A100/B0。
     * 此时 B 重算仍有自己的 150 在途，不能把 A 已到的 100 再扣一次；新单确认前旧占用不释放。
     */
    @Test
    void sharedTransit_partialNetReceiptsAndRecalc_allocateOnceByUseId() {
        Fixture f = fixture(null);
        long po = approvedStockPo(f, "300", LocalDate.now().plusDays(3));
        long orderA = approvedOrder(f, LocalDate.now().plusDays(60));
        long orderB = approvedOrder(f, LocalDate.now().plusDays(60));
        MrpCreateReq requestA = new MrpCreateReq(); requestA.setOrderIds(List.of(orderA));
        MrpCreateReq requestB = new MrpCreateReq(); requestB.setOrderIds(List.of(orderB));
        long calcB = mrpService.create(requestB).id();
        long calcA = mrpService.create(requestA).id();
        mrpService.confirm(calcA, new DocActionReq(0, null));

        // 两张草稿都曾看到 300；A 确认后，B 不能凭旧可用量直接确认。
        assertThatThrownBy(() -> mrpService.confirm(calcB, new DocActionReq(0, null)))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ErrorCodes.BIZ_ERROR);
                    assertThat(e.getMessage()).contains("可用量已变化");
                });
        assertThat(mrpService.detail(calcB).getStatus()).isEqualTo("DRAFT");
        mrpService.recalc(calcB, new DocActionReq(0, null));
        MrpCalcDetailVO b = mrpService.detail(calcB);
        assertThat(b.getItems().getFirst().getAvailTransitQty()).isEqualByComparingTo("150");
        mrpService.confirm(calcB, new DocActionReq(b.getVersion(), null));
        assertThat(calcB).isLessThan(calcA);
        long useA = jdbcTemplate.queryForObject("""
                SELECT t.id FROM mrp_calc_transit t JOIN mrp_calc_item i ON i.id=t.calc_item_id
                WHERE i.calc_id=?""", Long.class, calcA);
        long useB = jdbcTemplate.queryForObject("""
                SELECT t.id FROM mrp_calc_transit t JOIN mrp_calc_item i ON i.id=t.calc_item_id
                WHERE i.calc_id=?""", Long.class, calcB);
        assertThat(useA).as("到货先分给更小的 use.id，不按 calc.id 排序").isLessThan(useB);
        assertSharedTransit(f, po, calcA, calcB, "0", "0", "0", "0");

        receive(f, po, "200");
        assertSharedTransit(f, po, calcA, calcB, "200", "0", "150", "50");
        postFromPo(po, stockReq(f, po, InvDocType.PURCHASE_RETURN, "100"));
        assertSharedTransit(f, po, calcA, calcB, "200", "100", "100", "0");

        long nextB = mrpService.recalc(calcB, new DocActionReq(mrpService.detail(calcB).getVersion(), null)).id();
        MrpCalcDetailVO next = mrpService.detail(nextB);
        assertThat(next.getStatus()).isEqualTo("DRAFT");
        assertThat(next.getPrevCalcId()).isEqualTo(calcB);
        assertThat(mrpService.detail(calcB).getStatus()).isEqualTo("CONFIRMED");
        assertSharedTransit(f, po, calcA, calcB, "200", "100", "100", "0");
        assertThat(next.getItems()).singleElement().satisfies(row -> {
            assertThat(row.getAvailStockQty()).as("A 已到的 100 仍占着库存，B 不再分一次").isZero();
            assertThat(row.getUseStockQty()).isZero();
            assertThat(row.getAvailTransitQty()).as("未到 200 - A 未到占用 50 = B 可用 150").isEqualByComparingTo("150");
            assertThat(row.getUseTransitQty()).isEqualByComparingTo("150");
            assertThat(row.getNetQty()).isZero();
            assertThat(row.getSuggestQty()).isZero();
        });

        mrpService.confirm(nextB, new DocActionReq(next.getVersion(), null));
        assertThat(mrpService.detail(calcB)).satisfies(old -> {
            assertThat(old.getStatus()).isEqualTo("CLOSED");
            assertThat(old.getCloseReason()).isEqualTo("RECALC");
            assertThat(old.getItems().getFirst().getTransitUses().getFirst().arrivedQty()).isZero();
        });
        assertThat(mrpService.detail(nextB).getStatus()).isEqualTo("CONFIRMED");
        assertSharedTransit(f, po, calcA, nextB, "200", "100", "100", "0");
    }

    /** 同一来源行的已到只分一次；草稿不抢占、关闭的旧单不再占用，库存 + 在途没有虚增的公共可用量。 */
    private void assertSharedTransit(Fixture f, long po, long firstCalc, long secondCalc,
                                     String received, String returned, String firstArrived, String secondArrived) {
        var purchase = purchaseOrderService.detail(po).getItems().getFirst();
        assertThat(purchase.getReceivedQty()).isEqualByComparingTo(received);
        assertThat(purchase.getReturnedQty()).isEqualByComparingTo(returned);
        BigDecimal net = new BigDecimal(received).subtract(new BigDecimal(returned));
        BigDecimal allocated = BigDecimal.ZERO;
        for (int i = 0; i < 2; i++) {
            var row = mrpService.detail(i == 0 ? firstCalc : secondCalc).getItems().getFirst();
            String arrived = i == 0 ? firstArrived : secondArrived;
            assertThat(row.getUseStockQty()).isZero();
            assertThat(row.getUseTransitQty()).isEqualByComparingTo("150");
            assertThat(row.getReceivedQty()).as("备货采购只经 transitUses 计到货，不另作自购入库").isZero();
            assertThat(row.getTransitUses()).singleElement().satisfies(use -> {
                assertThat(use.purchaseItemId()).isEqualTo(purchase.getId());
                assertThat(use.qty()).isEqualByComparingTo("150");
                assertThat(use.arrivedQty()).isEqualByComparingTo(arrived);
            });
            allocated = allocated.add(row.getTransitUses().getFirst().arrivedQty());
            assertThat(row.getShortQty()).isEqualByComparingTo(new BigDecimal("150").subtract(new BigDecimal(arrived)));
        }
        assertThat(allocated).as("两单到货之和只等于来源净入库").isEqualByComparingTo(net);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COALESCE(SUM(qty), 0) FROM inv_stock WHERE warehouse_id=? AND material_sku_id=?
                  AND owner_type='OWN' AND owner_id=0 AND location_id=0""", BigDecimal.class, f.warehouse, f.sku))
                .isEqualByComparingTo(net);
        assertThat(supplyService.materialSupply(List.of(f.sku))).singleElement().satisfies(supply -> {
            assertThat(supply.heldQty()).isEqualByComparingTo("300");
            assertThat(supply.transits()).singleElement().satisfies(transit -> {
                assertThat(transit.warehouseId()).isEqualTo(f.warehouse);
                assertThat(transit.qty()).isEqualByComparingTo(new BigDecimal("300").subtract(net));
                assertThat(net.add(transit.qty()).subtract(supply.heldQty())).as("公共可用库存加在途").isZero();
            });
        });
        assertThat(jdbcTemplate.queryForList("""
                SELECT DISTINCT i.calc_id FROM mrp_calc_transit t JOIN mrp_calc_item i ON i.id=t.calc_item_id
                JOIN mrp_calc c ON c.id=i.calc_id WHERE t.purchase_item_id=? AND c.status='CONFIRMED'""",
                Long.class, purchase.getId())).containsExactlyInAnyOrder(firstCalc, secondCalc);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "7.123"})
    void splitYardReceiptAndMergedReturnPreserveOpeningStock(String opening) {
        Fixture fixture = yardFixture();
        if (!opening.equals("0")) {
            jdbcTemplate.update("INSERT INTO inv_stock (warehouse_id, material_sku_id, qty) VALUES (?, ?, ?)",
                    fixture.warehouse, fixture.sku, new BigDecimal(opening));
        }
        long purchase = approvedStockPo(fixture, "2", LocalDate.now().plusDays(3));
        var receipt = invDocService.fromSource(BizType.PURCHASE_ORDER, purchase,
                splitStockReq(fixture, purchase, InvDocType.PURCHASE_IN, "1", "1"));
        assertThat(invDocService.detail(receipt.id()).getItems()).allSatisfy(item -> {
            assertThat(item.getQty()).isEqualByComparingTo("0.914");
            assertThat(item.getAmount()).isEqualByComparingTo("1.01");
        });
        post(receipt);
        var lines = invDocService.detail(receipt.id()).getItems();
        assertThat(lines).hasSize(2);
        assertThat(lines.getFirst().getQty()).isEqualByComparingTo("0.914");
        assertThat(lines.getFirst().getAmount()).isEqualByComparingTo("1.01");
        assertThat(lines.getLast().getQty()).isEqualByComparingTo("0.915");
        assertThat(lines.getLast().getAmount()).isEqualByComparingTo("1.00");
        long returned = postFromPo(purchase, stockReq(fixture, purchase, InvDocType.PURCHASE_RETURN, "2"));
        assertThat(invDocService.detail(returned).getItems()).singleElement().satisfies(item -> {
            assertThat(item.getQty()).isEqualByComparingTo("1.829");
            assertThat(item.getAmount()).isEqualByComparingTo("2.01");
        });
        assertYardBalance(fixture, purchase, opening, 2);
    }

    @Test
    void mergedYardReceiptAndSplitReturnBalance() {
        Fixture fixture = yardFixture();
        long purchase = approvedStockPo(fixture, "2", LocalDate.now().plusDays(3));
        receive(fixture, purchase, "2");
        postFromPo(purchase, splitStockReq(fixture, purchase, InvDocType.PURCHASE_RETURN, "1", "1"));
        assertYardBalance(fixture, purchase, "0", 2);
    }

    @Test
    void separateYardReturnsReverseInPostingOrderWithoutResidue() {
        Fixture fixture = yardFixture();
        long purchase = approvedStockPo(fixture, "2", LocalDate.now().plusDays(3));
        long receipt = postFromPo(purchase, stockReq(fixture, purchase, InvDocType.PURCHASE_IN, "2"));
        long first = postFromPo(purchase, stockReq(fixture, purchase, InvDocType.PURCHASE_RETURN, "1"));
        long last = postFromPo(purchase, stockReq(fixture, purchase, InvDocType.PURCHASE_RETURN, "1"));
        assertYardBalance(fixture, purchase, "0", 3);
        String lastNo = invDocService.detail(last).getNo();
        assertThatThrownBy(() -> invDocService.act(first, "unaudit", new DocActionReq(invDocService.detail(first).getVersion(), null)))
                .isInstanceOf(BizException.class).hasMessageContaining("尾差").hasMessageContaining(lastNo);
        assertYardBalance(fixture, purchase, "0", 3);
        for (long id : List.of(last, first, receipt)) {
            invDocService.act(id, "unaudit", new DocActionReq(invDocService.detail(id).getVersion(), null));
            assertThat(stockLogCount(id)).isEqualTo(2);
        }
        assertYardBalance(fixture, purchase, "0", 0);
    }

    private Fixture yardFixture() {
        Fixture fixture = fixture(null);
        jdbcTemplate.update("UPDATE bas_material SET purchase_unit='YARD', conversion_factor=0.9144, ref_price=1.0050 WHERE id=?",
                fixture.material);
        return fixture;
    }

    private void assertYardBalance(Fixture fixture, long purchase, String opening, int docs) {
        String gross = docs == 0 ? "0" : "2";
        assertReceiptTotals(fixture, purchase, gross, gross, opening);
        assertThat(jdbcTemplate.queryForObject("SELECT sum(change_qty) FROM inv_stock_log WHERE material_sku_id=?",
                BigDecimal.class, fixture.sku)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT sum(amount) FROM inv_stock_log WHERE material_sku_id=?",
                BigDecimal.class, fixture.sku)).isZero();
        PendingStatementQuery query = new PendingStatementQuery();
        query.setCompanyId(fixture.company);
        query.setPartnerId(fixture.supplier);
        var pending = statementService.pending(query).getList();
        if (docs == 0) {
            assertThat(pending).isEmpty();
        } else {
            assertThat(pending).singleElement().satisfies(row -> {
                assertThat(row.getDocCount()).isEqualTo(docs);
                assertThat(row.getAmount()).isZero();
            });
        }
    }

    @Test
    void reverseWithRoundingResidueRollsBackBeforeStockAndNamesLaterReturn() {
        Fixture f = fixture(null);
        jdbcTemplate.update("UPDATE bas_material SET purchase_unit='YARD', conversion_factor=0.9144, ref_price=10.15 WHERE id=?",
                f.material);
        long po = approvedStockPo(f, "3", LocalDate.now().plusDays(3));
        long a = postFromPo(po, stockReq(f, po, InvDocType.PURCHASE_IN, "1.5"));
        long b = postFromPo(po, stockReq(f, po, InvDocType.PURCHASE_IN, "1.5"));
        long returned = postFromPo(po, stockReq(f, po, InvDocType.PURCHASE_RETURN, "1.5"));
        var original = invDocService.detail(b);
        String no = invDocService.detail(returned).getNo();
        assertThatThrownBy(() -> invDocService.act(b, "unaudit", new DocActionReq(original.getVersion(), null)))
                .isInstanceOf(BizException.class).hasMessageContaining("尾差").hasMessageContaining(no);
        assertThat(invDocService.detail(b).getVersion()).isEqualTo(original.getVersion());
        assertThat(stockLogCount(b)).isEqualTo(1);
        assertReceiptTotals(f, po, "3", "1.5", "1.372");

        for (long id : List.of(returned, b, a)) {
            invDocService.act(id, "unaudit", new DocActionReq(invDocService.detail(id).getVersion(), null));
            assertThat(stockLogCount(id)).isEqualTo(2);
        }
        assertReceiptTotals(f, po, "0", "0", "0");
        assertThat(jdbcTemplate.queryForObject("SELECT sum(amount) FROM inv_stock_log WHERE material_sku_id=?",
                BigDecimal.class, f.sku)).isZero();
    }

    /** 同一采购行按缸号拆行：新建、增行保存、过账、退货、反审核、作废都保留独立明细，来源按合计回写。 */
    @Test
    void splitDyeLotsPersistThroughDraftPostingReturnAndReversal() {
        Fixture f = fixture(null);
        long po = approvedStockPo(f, "100", LocalDate.now().plusDays(3));
        long sourceItem = purchaseOrderService.detail(po).getItems().getFirst().getId();
        long receipt = invDocService.fromSource(BizType.PURCHASE_ORDER, po,
                splitStockReq(f, po, InvDocType.PURCHASE_IN, "40", "30")).id();
        InvDocDetailVO draft = invDocService.detail(receipt);
        assertThat(draft.getStatus()).isEqualTo("DRAFT");
        assertThat(draft.getItems()).extracting(InvDocItemVO::getDyeLot).containsExactly("LOT-1", "LOT-2");
        assertThat(draft.getItems()).allSatisfy(i -> assertThat(i.getSourceItemId()).isEqualTo(sourceItem));
        assertReceiptTotals(f, po, "0", "0", "0");

        // 原行带自己的 id，新拆出的第三行不带 id；保存后不能覆盖或合并同一来源的行。
        int version = invDocService.update(receipt, splitSaveReq(draft, "25", "35", "15"));
        InvDocDetailVO saved = invDocService.detail(receipt);
        assertThat(saved.getVersion()).isEqualTo(version);
        assertThat(saved.getItems()).extracting(InvDocItemVO::getId).doesNotHaveDuplicates()
                .containsAll(draft.getItems().stream().map(InvDocItemVO::getId).toList());
        assertThat(saved.getItems()).extracting(InvDocItemVO::getDyeLot).containsExactly("LOT-1", "LOT-2", "LOT-3");
        assertThat(saved.getItems()).extracting(InvDocItemVO::getRolls).containsExactly(1, 2, 3);
        assertThat(saved.getItems()).allSatisfy(i -> assertThat(i.getSourceItemId()).isEqualTo(sourceItem));
        TestIdentity.asAuditor(jdbcTemplate, () -> invDocService.act(receipt, "audit", new DocActionReq(version, null)));
        assertReceiptTotals(f, po, "75", "0", "75");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inv_stock WHERE material_sku_id=?", Long.class, f.sku))
                .as("库存按仓库和 SKU 合并，不按缸号分余额").isEqualTo(1);
        assertThat(jdbcTemplate.queryForList("SELECT dye_lot FROM inv_stock_log WHERE inv_doc_id=? ORDER BY id",
                String.class, receipt)).containsExactly("LOT-1", "LOT-2", "LOT-3");
        assertThat(jdbcTemplate.queryForObject("SELECT SUM(amount) FROM inv_stock_log WHERE inv_doc_id=?",
                BigDecimal.class, receipt)).isEqualByComparingTo("1500");

        long returned = invDocService.fromSource(BizType.PURCHASE_ORDER, po,
                splitStockReq(f, po, InvDocType.PURCHASE_RETURN, "10", "5")).id();
        int returnVersion = invDocService.update(returned, splitSaveReq(invDocService.detail(returned), "6", "9"));
        TestIdentity.asAuditor(jdbcTemplate,
                () -> invDocService.act(returned, "audit", new DocActionReq(returnVersion, null)));
        assertReceiptTotals(f, po, "75", "15", "60");
        assertThat(stockLogCount(returned)).isEqualTo(2);

        assertThatThrownBy(() -> invDocService.act(receipt, "unaudit",
                new DocActionReq(invDocService.detail(receipt).getVersion(), null)))
                .isInstanceOf(BizException.class).hasMessageContaining("先反审核退货单");
        assertThat(invDocService.detail(receipt).getStatus()).isEqualTo("APPROVED");
        assertThat(stockLogCount(receipt)).isEqualTo(3);
        assertReceiptTotals(f, po, "75", "15", "60");

        invDocService.act(returned, "unaudit", new DocActionReq(invDocService.detail(returned).getVersion(), null));
        assertReceiptTotals(f, po, "75", "0", "75");
        invDocService.act(returned, "void", new DocActionReq(invDocService.detail(returned).getVersion(), "拆缸退货作废"));
        assertThat(invDocService.detail(returned).getStatus()).isEqualTo("VOIDED");
        assertThat(stockLogCount(returned)).as("作废不重复冲销").isEqualTo(4);
        assertReceiptTotals(f, po, "75", "0", "75");

        invDocService.act(receipt, "unaudit", new DocActionReq(invDocService.detail(receipt).getVersion(), null));
        assertReceiptTotals(f, po, "0", "0", "0");
        assertThat(purchaseOrderService.detail(po).getStatus()).isEqualTo("APPROVED");
        assertThatThrownBy(() -> invDocService.update(receipt, splitSaveReq(invDocService.detail(receipt), "75")))
                .isInstanceOf(BizException.class).hasMessageContaining("过过账，不能删");
        invDocService.act(receipt, "void", new DocActionReq(invDocService.detail(receipt).getVersion(), "拆缸入库作废"));
        assertThat(invDocService.detail(receipt).getStatus()).isEqualTo("VOIDED");
        assertThat(stockLogCount(receipt)).isEqualTo(6);
        assertReceiptTotals(f, po, "0", "0", "0");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM inv_stock_log r JOIN inv_stock_log original ON original.id=r.reversal_of_log_id
                WHERE original.inv_doc_id IN (?, ?)""", Long.class, receipt, returned)).isEqualTo(5);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM inv_stock_log r JOIN inv_stock_log original ON original.id=r.reversal_of_log_id
                WHERE original.inv_doc_id IN (?, ?) AND
                  (r.inv_doc_item_id IS DISTINCT FROM original.inv_doc_item_id
                   OR r.dye_lot IS DISTINCT FROM original.dye_lot
                   OR r.change_qty <> -original.change_qty OR r.amount <> -original.amount)
                """, Long.class, receipt, returned)).as("每个缸号逐笔按原数量、金额冲销").isZero();
    }

    /** 每个拆行单看均未超限、合计超限时，新建和保存都必须整单回滚，入库与退货一致。 */
    @Test
    void splitDyeLotsEnforceAggregateLimitsOnDraftCreateAndUpdate() {
        Fixture f = fixture(null);
        long po = approvedStockPo(f, "100", LocalDate.now().plusDays(3));
        assertThatThrownBy(() -> invDocService.fromSource(BizType.PURCHASE_ORDER, po,
                splitStockReq(f, po, InvDocType.PURCHASE_IN, "54", "52")))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.OVER_LIMIT));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inv_doc WHERE source_type='PURCHASE_ORDER' AND source_id=?",
                Long.class, po)).isZero();
        long receipt = invDocService.fromSource(BizType.PURCHASE_ORDER, po,
                splitStockReq(f, po, InvDocType.PURCHASE_IN, "40", "30")).id();
        InvDocDetailVO draft = invDocService.detail(receipt);
        assertThatThrownBy(() -> invDocService.update(receipt, splitSaveReq(draft, "54", "52")))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.OVER_LIMIT));
        InvDocDetailVO unchanged = invDocService.detail(receipt);
        assertThat(unchanged.getVersion()).isEqualTo(draft.getVersion());
        assertThat(unchanged.getItems()).extracting(InvDocItemVO::getPurchaseQty)
                .usingElementComparator(BigDecimal::compareTo).containsExactly(new BigDecimal("40"), new BigDecimal("30"));
        assertReceiptTotals(f, po, "0", "0", "0");
        TestIdentity.asAuditor(jdbcTemplate,
                () -> invDocService.act(receipt, "audit", new DocActionReq(draft.getVersion(), null)));

        assertThatThrownBy(() -> invDocService.fromSource(BizType.PURCHASE_ORDER, po,
                splitStockReq(f, po, InvDocType.PURCHASE_RETURN, "40", "31")))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.OVER_LIMIT));
        long returned = invDocService.fromSource(BizType.PURCHASE_ORDER, po,
                splitStockReq(f, po, InvDocType.PURCHASE_RETURN, "20", "10")).id();
        InvDocDetailVO returnDraft = invDocService.detail(returned);
        assertThatThrownBy(() -> invDocService.update(returned, splitSaveReq(returnDraft, "36", "35")))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.OVER_LIMIT));
        InvDocDetailVO unchangedReturn = invDocService.detail(returned);
        assertThat(unchangedReturn.getVersion()).isEqualTo(returnDraft.getVersion());
        assertThat(unchangedReturn.getItems()).extracting(InvDocItemVO::getPurchaseQty)
                .usingElementComparator(BigDecimal::compareTo).containsExactly(new BigDecimal("20"), new BigDecimal("10"));
        assertThat(stockLogCount(returned)).isZero();
        assertReceiptTotals(f, po, "70", "0", "70");
    }

    /** 草稿不占采购额度：别的入库先过账后，审核仍按拆行合计重新查上限，失败不留状态、回写或库存日志。 */
    @Test
    void splitDyeLotAuditRechecksAggregateAfterOtherReceipts() {
        Fixture f = fixture(null);
        long po = approvedStockPo(f, "100", LocalDate.now().plusDays(3));
        long receipt = invDocService.fromSource(BizType.PURCHASE_ORDER, po,
                splitStockReq(f, po, InvDocType.PURCHASE_IN, "50", "40")).id();
        receive(f, po, "20");
        InvDocDetailVO draft = invDocService.detail(receipt);
        assertThatThrownBy(() -> TestIdentity.asAuditor(jdbcTemplate,
                () -> invDocService.act(receipt, "audit", new DocActionReq(draft.getVersion(), null))))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.OVER_LIMIT));
        assertThat(invDocService.detail(receipt).getStatus()).isEqualTo("DRAFT");
        assertThat(invDocService.detail(receipt).getVersion()).isEqualTo(draft.getVersion());
        assertThat(stockLogCount(receipt)).isZero();
        assertReceiptTotals(f, po, "20", "0", "20");

        int version = invDocService.update(receipt, splitSaveReq(draft, "50", "35"));
        TestIdentity.asAuditor(jdbcTemplate, () -> invDocService.act(receipt, "audit", new DocActionReq(version, null)));
        assertReceiptTotals(f, po, "105", "0", "105");
        assertThat(purchaseOrderService.detail(po).getStatus()).isEqualTo("DONE");
        assertThat(stockLogCount(receipt)).isEqualTo(2);
    }

    @Test
    void reverseReturnAfterReplacementCannotBreakReceiptCap_andRollsBackAll() {
        Fixture f = fixture(null);
        long po = approvedStockPo(f, "100", LocalDate.now().plusDays(3));
        receive(f, po, "100");
        long returned = postFromPo(po, stockReq(f, po, InvDocType.PURCHASE_RETURN, "50"));
        long replacement = postFromPo(po, stockReq(f, po, InvDocType.PURCHASE_IN, "50"));
        long logs = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inv_stock_log WHERE material_sku_id=?", Long.class, f.sku);
        int version = invDocService.detail(returned).getVersion();
        assertThatThrownBy(() -> invDocService.act(returned, "unaudit", new DocActionReq(version, null)))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(1004);
        assertThat(invDocService.detail(returned).getStatus()).isEqualTo("APPROVED");
        assertThat(invDocService.detail(returned).getVersion()).isEqualTo(version);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inv_stock_log WHERE material_sku_id=?", Long.class, f.sku)).isEqualTo(logs);
        assertThat(purchaseOrderService.detail(po).getItems().getFirst().getReturnedQty()).isEqualByComparingTo("50");
        assertThat(purchaseOrderService.detail(po).getReceivedQty()).isEqualByComparingTo("100");
        invDocService.act(replacement, "unaudit", new DocActionReq(invDocService.detail(replacement).getVersion(), null));
        invDocService.act(returned, "unaudit", new DocActionReq(version, null));
        assertThat(purchaseOrderService.detail(po).getItems().getFirst().getReturnedQty()).isZero();
        assertThat(purchaseOrderService.detail(po).getReceivedQty()).isEqualByComparingTo("100");
    }

    @Test
    void fromSourceRetryIsIdempotentIncludingConcurrentCallsAndRollback() throws Exception {
        Fixture f = fixture(null);
        long po = approvedStockPo(f, "100", LocalDate.now().plusDays(3));
        InvDocFromSourceReq req = stockReq(f, po, InvDocType.PURCHASE_IN, "60");
        var pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            java.util.concurrent.Callable<java.util.Optional<com.lingmao.scm.module.inventory.dto.InvDocCreatedVO>> action = () -> {
                loginAs(f.user); start.await();
                try { return java.util.Optional.of(invDocService.fromSource(BizType.PURCHASE_ORDER, po, req)); }
                catch (com.lingmao.scm.common.idempotency.IdempotencyInProgress processing) {
                    return java.util.Optional.empty();
                }
                finally { TestIdentity.clear(); }
            };
            var one = pool.submit(action); var two = pool.submit(action); start.countDown();
            var first = one.get(15, TimeUnit.SECONDS);
            var second = two.get(15, TimeUnit.SECONDS);
            assertThat(first.isPresent() || second.isPresent()).as("至少一个并发调用完成原始入账").isTrue();
            // The processing response is deliberately immediate. After both
            // transactions finish, the same UUID and body must replay one result.
            var replay = invDocService.fromSource(BizType.PURCHASE_ORDER, po, req);
            first.ifPresent(result -> assertThat(result).isEqualTo(replay));
            second.ifPresent(result -> assertThat(result).isEqualTo(replay));
            assertThat(invDocService.fromSource(BizType.PURCHASE_ORDER, po, req)).isEqualTo(replay);
        } finally { pool.shutdownNow(); }
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inv_doc WHERE source_type='PURCHASE_ORDER' AND source_id=?", Long.class, po)).isEqualTo(1);
        long created = jdbcTemplate.queryForObject("SELECT id FROM inv_doc WHERE source_type='PURCHASE_ORDER' AND source_id=?", Long.class, po);
        TestIdentity.asAuditor(jdbcTemplate, () -> invDocService.act(created, "audit", new DocActionReq(0, null)));
        assertThat(purchaseOrderService.detail(po).getReceivedQty()).isEqualByComparingTo("60");
        req.getItems().getFirst().setQty(new BigDecimal("61"));
        assertThatThrownBy(() -> invDocService.fromSource(BizType.PURCHASE_ORDER, po, req))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(1002);
        InvDocFromSourceReq rejected = stockReq(f, po, InvDocType.PURCHASE_IN, "50");
        assertThatThrownBy(() -> invDocService.fromSource(BizType.PURCHASE_ORDER, po, rejected))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(1004);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM biz_action_request WHERE client_action_id=?", Long.class, rejected.getClientActionId())).isZero();
        rejected.getItems().getFirst().setQty(new BigDecimal("30"));
        var retry = invDocService.fromSource(BizType.PURCHASE_ORDER, po, rejected);
        assertThat(invDocService.fromSource(BizType.PURCHASE_ORDER, po, rejected)).isEqualTo(retry);
        post(retry);
        assertThat(purchaseOrderService.detail(po).getReceivedQty()).isEqualByComparingTo("90");
    }

    /** RFC010：等待采购源单锁的过账事务不能先占库存行，避免与采购审核的锁序相反。 */
    @Test
    void postingWaitsForSourceBeforeTakingStockLock() throws Exception {
        Fixture f = fixture(null);
        long po = approvedStockPo(f, "100", LocalDate.now().plusDays(3));
        jdbcTemplate.update("INSERT INTO inv_stock (warehouse_id, material_sku_id, qty) VALUES (?, ?, 0)", f.warehouse, f.sku);
        InvDocFromSourceReq req = stockReq(f, po, InvDocType.PURCHASE_IN, "20");
        long doc = invDocService.fromSource(BizType.PURCHASE_ORDER, po, req).id();
        TestIdentity.auditorOf(jdbcTemplate, f.user);   // 审核人先建好，别在等锁的事务里建
        assertWaitsOnPoBeforeRow(f.user, po,
                () -> TestIdentity.asAuditor(jdbcTemplate, () -> invDocService.act(doc, "audit", new DocActionReq(0, null))), """
                SELECT id FROM inv_stock WHERE warehouse_id=? AND material_sku_id=?
                  AND owner_type='OWN' AND owner_id=0 AND location_id=0 FOR UPDATE NOWAIT""", f.warehouse, f.sku);
        assertThat(purchaseOrderService.detail(po).getReceivedQty()).isEqualByComparingTo("20");
        assertThat(jdbcTemplate.queryForObject("SELECT qty FROM inv_stock WHERE warehouse_id=? AND material_sku_id=?",
                BigDecimal.class, f.warehouse, f.sku)).isEqualByComparingTo("20");
        // 原缺陷在反方向：若先持库存再等采购头，此 NOWAIT 探针必失败。
        assertWaitsOnPoBeforeRow(f.user, po, () -> invDocService.act(doc, "unaudit", new DocActionReq(1, null)), """
                SELECT id FROM inv_stock WHERE warehouse_id=? AND material_sku_id=?
                  AND owner_type='OWN' AND owner_id=0 AND location_id=0 FOR UPDATE NOWAIT""", f.warehouse, f.sku);
        assertThat(invDocService.detail(doc).getStatus()).isEqualTo("DRAFT");
        assertThat(purchaseOrderService.detail(po).getReceivedQty()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT qty FROM inv_stock WHERE warehouse_id=? AND material_sku_id=?",
                BigDecimal.class, f.warehouse, f.sku)).isZero();
    }

    /** RFC010：重算确认必须先锁待改挂采购行的单头，再锁行，不能与采购审核形成头/行反序。 */
    @Test
    void recalcWaitsForPurchaseHeadBeforeRepointingItsItems() throws Exception {
        Fixture f = fixture(null);
        long orderId = approvedOrder(f, LocalDate.now().plusDays(60));
        MrpCreateReq req = new MrpCreateReq(); req.setOrderIds(List.of(orderId));
        long old = mrpService.create(req).id();
        var original = mrpService.detail(old);
        FromMrpReq from = new FromMrpReq(); from.setCalcId(old); from.setVersion(original.getVersion());
        from.setItemIds(List.of(original.getItems().getFirst().getId()));
        long po = purchaseOrderService.fromMrp(from).getFirst().id();
        long next = mrpService.recalc(old, new DocActionReq(mrpService.detail(old).getVersion(), null)).id();
        int version = mrpService.detail(next).getVersion();
        assertWaitsOnPoBeforeRow(f.user, po, () -> mrpService.confirm(next, new DocActionReq(version, null)),
                "SELECT id FROM pur_order_item WHERE purchase_order_id=? FOR UPDATE NOWAIT", po);
        assertThat(purchaseOrderService.detail(po).getItems().getFirst().getCalcItemId())
                .isEqualTo(mrpService.detail(next).getItems().getFirst().getId());
        assertThat(mrpService.detail(old).getStatus()).isEqualTo("CLOSED");
    }

    private void assertWaitsOnPoBeforeRow(long user, long po, Runnable action, String probeSql, long... keys) throws Exception {
        var pool = Executors.newSingleThreadExecutor();
        CompletableFuture<Integer> workerPid = new CompletableFuture<>();
        try (var blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            int blockerPid;
            try (var statement = blocker.createStatement(); var rows = statement.executeQuery("SELECT pg_backend_pid()")) {
                rows.next(); blockerPid = rows.getInt(1);
            }
            try (var statement = blocker.prepareStatement("SELECT id FROM pur_order WHERE id=? FOR UPDATE")) {
                statement.setLong(1, po); statement.executeQuery().close();
            }
            var posting = pool.submit(() -> {
                loginAs(user);
                try {
                    new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                        jdbcTemplate.execute("SET LOCAL lock_timeout='8s'");
                        workerPid.complete(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                        action.run();
                    });
                } finally { TestIdentity.clear(); }
            });
            try {
                int pid = workerPid.get(5, TimeUnit.SECONDS);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                boolean blocked = false;
                while (System.nanoTime() < deadline) {
                    blocked = Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                            "SELECT ? = ANY(pg_blocking_pids(?))", Boolean.class, blockerPid, pid));
                    if (blocked) break;
                    Thread.sleep(20);
                }
                assertThat(blocked).as("worker must be waiting on the held purchase head").isTrue();
                try (var probe = dataSource.getConnection()) {
                    probe.setAutoCommit(false);
                    try (var statement = probe.prepareStatement(probeSql)) {
                        for (int i = 0; i < keys.length; i++) statement.setLong(i + 1, keys[i]);
                        try (var rows = statement.executeQuery()) { assertThat(rows.next()).isTrue(); }
                    } finally { probe.rollback(); }
                }
            } finally { blocker.rollback(); }
            posting.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    /**
     * RFC010 §4.2（11-17 定）：订单审核以后才停用的物料 SKU 不挡算料，需求照样算出来、不悄悄漏料；
     * 拿它下采购单时才拦，提示已停用、要换一个
     */
    @Test
    void mrpKeepsMaterialSkuDisabledAfterOrderApproved() {
        Fixture f = fixture(null);
        long orderId = approvedOrder(f, LocalDate.now().plusDays(60));
        jdbcTemplate.update("UPDATE bas_material_sku SET status=0 WHERE id=?", f.sku);
        MrpCreateReq req = new MrpCreateReq(); req.setOrderIds(List.of(orderId));
        MrpCalcDetailVO d = mrpService.detail(mrpService.create(req).id());
        assertThat(d.getItems()).filteredOn(i -> Long.valueOf(f.sku).equals(i.getMaterialSkuId())).singleElement()
                .satisfies(i -> assertThat(i.getNeedQty()).isPositive());
        assertThatThrownBy(() -> purchaseOrderService.create(poReq(f, "10", null)))
                .isInstanceOf(BizException.class).hasMessageContaining("已停用");
    }

    /**
     * 补货（PRD §6.6.7 验收 3）：最小库存 300、库存 120、起订量 100 → 差 180、建议 180；生成备货采购单草稿后行上挂着它；
     * 审核后库存 + 在途 = 300，不再提醒
     */
    @Test
    void reorder() {
        Fixture f = fixture(new BigDecimal("300"));
        jdbcTemplate.update("UPDATE bas_material SET moq = 100 WHERE id = ?", f.material);
        jdbcTemplate.update("INSERT INTO inv_stock (warehouse_id, material_sku_id, qty) VALUES (?, ?, 120)", f.warehouse, f.sku);

        ReorderRowVO r = reorderRow(f);
        assertThat(r.getGapQty()).isEqualByComparingTo("180");
        assertThat(r.getSuggestQty()).isEqualByComparingTo("180");
        assertThat(r.getDefaultSupplierId()).isEqualTo(f.supplier);
        assertThat(r.getPrice()).isEqualByComparingTo("20");
        assertThat(r.getOpenDrafts()).isEmpty();

        ReorderPickItem pick = new ReorderPickItem();
        pick.setMaterialSkuId(f.sku);
        pick.setSupplierId(f.supplier);
        pick.setQty(r.getSuggestQty());
        FromReorderReq req = new FromReorderReq();
        req.setItems(List.of(pick));
        req.setProductLine("APPAREL");
        long po = purchaseOrderService.fromReorder(req).getFirst().id();
        assertThat(purchaseOrderService.detail(po).getPurchaseType()).isEqualTo("STOCK");
        assertThat(reorderRow(f).getOpenDrafts()).extracting(ReorderRowVO.OpenDraft::id).containsExactly(po);

        purchaseOrderService.act(po, "submit", new DocActionReq(0, null));
        TestIdentity.asAuditor(jdbcTemplate, () -> purchaseOrderService.act(po, "audit", new DocActionReq(1, null)));
        assertThat(supplyService.reorderItems()).noneMatch(x -> x.getMaterialSkuId().equals(f.sku));
        assertThat(supplyService.materialSupply(List.of(f.sku))).singleElement().satisfies((SkuSupplyVO s) -> {
            assertThat(s.transits()).singleElement().satisfies(t -> assertThat(t.qty()).isEqualByComparingTo("180"));
            assertThat(s.belowSafety()).isFalse();
        });
    }

    /** 草稿规则：不是合作中的供应商存不了；单价和档案现价不一样要写原因；删草稿连同行一起删 */
    @Test
    void draftRules() {
        Fixture f = fixture(null);
        jdbcTemplate.update("""
                INSERT INTO prc_price (type, supplier_id, material_id, material_sku_id, price, unit, tax_pct, effective_date)
                VALUES ('MATERIAL', ?, ?, ?, 18, 'METER', 13, ?)""",
                f.supplier, f.material, f.sku, LocalDate.now().minusDays(1));

        PurchaseCreateReq req = poReq(f, "10", null);
        req.getItems().getFirst().setPrice(new BigDecimal("19"));
        assertThatThrownBy(() -> purchaseOrderService.create(req))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getMessage()).contains("要写原因"));
        req.getItems().getFirst().setPriceChangeReason("涨价");
        long id = purchaseOrderService.create(req).id();
        assertThat(purchaseOrderService.detail(id).getItems().getFirst().getArchivePrice()).isEqualByComparingTo("18");

        PurchaseCreateReq plain = poReq(f, "10", null);
        assertThat(purchaseOrderService.detail(purchaseOrderService.create(plain).id()).getItems().getFirst().getPrice())
                .isEqualByComparingTo("18");

        purchaseOrderService.delete(id);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM pur_order_item WHERE purchase_order_id = ?", Integer.class, id))
                .isZero();

        jdbcTemplate.update("UPDATE sup_supplier SET status = 'DISABLED' WHERE id = ?", f.supplier);
        assertThatThrownBy(() -> purchaseOrderService.create(poReq(f, "10", null)))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getMessage()).contains("合作中"));
    }

    /**
     * 规则（RFC 013 §2）：手工采购单选的品类线，供应商要做这条线；只看鞋类的人看不到服装的采购单（列表、详情 404）
     */
    @Test
    void productLine_supplierMustServe_andHiddenFromOtherLines() {
        Fixture f = fixture(null);
        jdbcTemplate.update("UPDATE sup_supplier SET product_lines = '{FOOTWEAR}' WHERE id = ?", f.supplier);
        assertThatThrownBy(() -> purchaseOrderService.create(poReq(f, "10", null)))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getMessage()).contains("不做服装"));

        jdbcTemplate.update("UPDATE sup_supplier SET product_lines = '{APPAREL,FOOTWEAR}' WHERE id = ?", f.supplier);
        long id = purchaseOrderService.create(poReq(f, "10", null)).id();
        assertThat(purchaseOrderService.detail(id).getProductLine()).isEqualTo("APPAREL");

        List<String> perms = new java.util.ArrayList<>(PERMS);
        perms.add("line:FOOTWEAR");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new LoginUser(f.user, "jti-it"), null, perms.stream().map(SimpleGrantedAuthority::new).toList()));
        PurchaseQuery q = new PurchaseQuery();
        q.setIds(List.of(id));
        assertThat(purchaseOrderService.page(q).getList()).isEmpty();
        assertThatThrownBy(() -> purchaseOrderService.detail(id))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(404));
    }

    // ---------- 超收冲抵在途（RFC 014） ----------

    /**
     * §2 的例子在真库上走一遍，单 2 交另一个仓（甲方 11-21：不同仓库也冲）：在途 950 → 500 → 530 → 0；
     * 待到料、物料库存页的在途（按仓）跟着变；两张单各记操作记录；冲抵表的合计和两列对得上
     */
    @Test
    void overReceiptOffsetsTransit_rfcExample() {
        Fixture f = fixture(null);
        long otherWarehouse = jdbcTemplate.queryForObject("INSERT INTO bas_warehouse (code, name, type) VALUES (?, ?, 'MATERIAL') RETURNING id",
                Long.class, "ITPW2" + f.skuCode.substring(4), "IT 物料二仓" + f.skuCode.substring(4));
        long po1 = approvedStockPo(f, "1000", null);
        long po2 = approvedStockPo(f, "1000", null, otherWarehouse);

        PurchaseArrivalQuery q = new PurchaseArrivalQuery();
        q.setSupplierId(f.supplier);
        assertThat(reportService.purchaseArrival(q).list()).extracting(r -> r.state()).containsExactly("NONE", "NONE");
        receive(f, po1, "500");
        receive(f, po1, "550");
        PurchaseItemVO line1 = purchaseOrderService.detail(po1).getItems().getFirst();
        PurchaseItemVO line2 = purchaseOrderService.detail(po2).getItems().getFirst();
        assertThat(line1.getOffsetOutQty()).isEqualByComparingTo("50");
        assertThat(line1.getOffsets()).singleElement().satisfies(o -> {
            assertThat(o.direction()).isEqualTo("OUT");
            assertThat(o.purchaseOrderId()).isEqualTo(po2);
        });
        assertThat(line2.getOffsetInQty()).isEqualByComparingTo("50");
        assertThat(line2.getOffsets()).singleElement().satisfies(o -> assertThat(o.warehouseName()).startsWith("IT 物料仓"));
        assertThat(line2.getPendingQty()).isEqualByComparingTo("950");
        assertThat(purchaseOrderService.detail(po2).getStatus()).isEqualTo("RUNNING");
        assertThat(transitByWarehouse(f)).containsExactly(java.util.Map.entry(otherWarehouse, new BigDecimal("950.000")));
        assertThat(offsetLogs(po1)).isEqualTo(1);
        assertThat(offsetLogs(po2)).isEqualTo(1);

        receive(f, po2, "450");
        assertThat(transit(f)).isEqualByComparingTo("500");
        assertThat(pendingOfSupplier(f)).isEqualByComparingTo("500");

        postFromPo(po1, stockReq(f, po1, InvDocType.PURCHASE_RETURN, "30"));
        assertThat(purchaseOrderService.detail(po1).getItems().getFirst().getOffsetOutQty()).isEqualByComparingTo("20");
        assertThat(purchaseOrderService.detail(po1).getStatus()).isEqualTo("DONE");
        assertThat(transit(f)).isEqualByComparingTo("530");
        assertThat(offsetLogs(po2)).isEqualTo(2);

        var all = reportService.purchaseArrival(q);
        assertThat(all.total()).isEqualTo(2);
        assertThat(all.sums()).singleElement().satisfies(sum -> {
            assertThat(sum.qty()).isEqualByComparingTo("2000");
            assertThat(sum.inQty()).isEqualByComparingTo("1470");
            assertThat(sum.pendingQty()).isEqualByComparingTo("530");
        });
        q.setState("OPEN");
        assertThat(reportService.purchaseArrival(q).list()).singleElement().satisfies(r -> {
            assertThat(r.purchaseOrderId()).isEqualTo(po2);
            assertThat(r.state()).isEqualTo("PARTIAL");
            assertThat(r.offsetIn()).isEqualByComparingTo("20");
            assertThat(r.pendingQty()).isEqualByComparingTo(purchaseOrderService.detail(po2).getItems().getFirst().getPendingQty());
        });
        q.setState("DONE");
        assertThat(reportService.purchaseArrival(q).list()).singleElement().satisfies(r -> {
            assertThat(r.purchaseOrderId()).isEqualTo(po1);
            assertThat(r.inQty()).isEqualByComparingTo("1020");
            assertThat(r.offsetOut()).isEqualByComparingTo("20");
            assertThat(r.pendingQty()).isZero();
        });
        assertThat(reportService.exportArrival(q)).isNotEmpty();

        // 结案的单不会再送：不在"没到齐"里，标 ENDED，不算进待送货合计（RFC 023 §18 审查补）
        jdbcTemplate.update("UPDATE pur_order SET status = 'CLOSED' WHERE id = ?", po2);
        q.setState("OPEN");
        assertThat(reportService.purchaseArrival(q).list()).isEmpty();
        q.setState(null);
        var ended = reportService.purchaseArrival(q);
        assertThat(ended.list()).filteredOn(r -> r.purchaseOrderId() == po2).singleElement()
                .satisfies(r -> assertThat(r.state()).isEqualTo("ENDED"));
        assertThat(ended.sums()).singleElement().satisfies(sum -> assertThat(sum.pendingQty()).isZero());
        jdbcTemplate.update("UPDATE pur_order SET status = 'RUNNING' WHERE id = ?", po2);

        receive(f, po2, "530");
        assertThat(transit(f)).isZero();
        assertThat(purchaseOrderService.detail(po2).getStatus()).isEqualTo("DONE");
        assertThat(purchaseOrderService.detail(po1).getReceivedQty()).as("列表、单头的已入库还是净入库").isEqualByComparingTo("1020");
        assertThat(offsetMismatches()).isEmpty();
    }

    /**
     * §8-2：反审核单 1 那张 1050 的入库单，冲出去的全退回来，单 2 未入库回到 550、单 1 回到已审核。
     * 决定 1：单 2 靠冲来的 50 到齐以后还能入库（详情出"到货入库"），入了把冲来的还回去，单 1 又变成普通的超收
     */
    @Test
    void offsetUndoneOnUnaudit_andDoneByOffsetStillReceives() {
        Fixture f = fixture(null);
        long po1 = approvedStockPo(f, "1000", null);
        long po2 = approvedStockPo(f, "1000", null);
        long over = postFromPo(po1, stockReq(f, po1, InvDocType.PURCHASE_IN, "1050"));
        receive(f, po2, "450");

        invDocService.act(over, "unaudit", new DocActionReq(invDocService.detail(over).getVersion(), null));
        assertThat(purchaseOrderService.detail(po2).getItems().getFirst().getPendingQty()).isEqualByComparingTo("550");
        assertThat(purchaseOrderService.detail(po2).getItems().getFirst().getOffsets()).isEmpty();
        assertThat(purchaseOrderService.detail(po1).getStatus()).isEqualTo("APPROVED");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM pur_over_offset o JOIN pur_order_item i ON i.id = o.from_item_id "
                + "WHERE i.purchase_order_id = ?", Long.class, po1)).isZero();

        int draftVersion = invDocService.detail(over).getVersion();
        TestIdentity.asAuditor(jdbcTemplate, () -> invDocService.act(over, "audit", new DocActionReq(draftVersion, null)));
        receive(f, po2, "500");
        PurchaseDetailVO done = purchaseOrderService.detail(po2);
        assertThat(done.getStatus()).isEqualTo("DONE");
        assertThat(done.getActions()).contains("receive");

        receive(f, po2, "50");
        assertThat(purchaseOrderService.detail(po2).getItems().getFirst().getOffsetInQty()).isZero();
        assertThat(purchaseOrderService.detail(po2).getStatus()).isEqualTo("DONE");
        assertThat(purchaseOrderService.detail(po2).getActions()).doesNotContain("receive");
        assertThat(purchaseOrderService.detail(po1).getItems().getFirst().getOffsetOutQty()).isZero();
        assertThat(offsetMismatches()).isEmpty();
    }

    /**
     * 库存页（用户 11-22 定）：还没有库存记录、有在途的格子也列，数量 0、id 空，明细和按物料都默认列（不用勾"含 0 库存"）；
     * 入齐、入库以后就是普通的库存行
     */
    @Test
    void stockPage_listsInTransitWithoutStock() {
        Fixture f = fixture(null);
        com.lingmao.scm.module.inventory.dto.StockQuery q = new com.lingmao.scm.module.inventory.dto.StockQuery();
        q.setKeyword(f.skuCode);
        assertThat(stockService.page(q).getList()).isEmpty();
        assertThat(stockService.summary(q).getList()).isEmpty();

        approvedStockPo(f, "100", LocalDate.now().plusDays(3));
        assertThat(stockService.page(q).getList()).singleElement().satisfies(r -> {
            assertThat(r.getId()).isNull();
            assertThat(r.getWarehouseId()).isEqualTo(f.warehouse);
            assertThat(r.getQty()).isZero();
        });
        assertThat(stockService.summary(q).getList()).singleElement()
                .satisfies(r -> assertThat(r.getTotalQty()).isZero());
        // 有库存记录、数量 0 的格子有在途也默认列；只是 0、没在途的还是藏着
        jdbcTemplate.update("INSERT INTO inv_stock (warehouse_id, material_sku_id, qty) VALUES (?, ?, 0)", f.warehouse, f.sku);
        assertThat(stockService.page(q).getList()).singleElement().satisfies(r -> assertThat(r.getId()).isNotNull());
        jdbcTemplate.update("UPDATE pur_order_item SET received_qty = qty WHERE material_sku_id = ?", f.sku);
        assertThat(stockService.page(q).getList()).isEmpty();
        q.setIncludeZero(true);
        assertThat(stockService.page(q).getList()).hasSize(1);
    }

    /**
     * 组键的 SQL 在真库上过一遍（复查 #1、#8）：直发工厂仓的单只和同一个工厂仓的单冲，不冲给物料仓的单（物料仓的单下得早也不冲）；
     * 物料仓的单多收了，同组只剩工厂仓的单和别的供应商的单，就不冲
     */
    @Test
    void overReceipt_staysWithinFactoryWarehouseAndSupplier() {
        Fixture f = fixture(null);
        String s = f.skuCode.substring(4);
        long factoryWh = jdbcTemplate.queryForObject(
                "INSERT INTO bas_warehouse (code, name, type, factory_id) VALUES (?, ?, 'FACTORY', ?) RETURNING id",
                Long.class, "ITPF" + s, "IT 工厂仓" + s, f.supplier);
        long poM = approvedStockPo(f, "1000", null);
        long poF1 = approvedStockPo(f, "1000", null, factoryWh);
        long poF2 = approvedStockPo(f, "1000", null, factoryWh);

        receive(f, poF1, "1050");
        assertThat(purchaseOrderService.detail(poF2).getItems().getFirst().getOffsetInQty()).isEqualByComparingTo("50");
        assertThat(purchaseOrderService.detail(poM).getItems().getFirst().getOffsetInQty()).isZero();

        long otherSupplier = jdbcTemplate.queryForObject(
                "INSERT INTO sup_supplier (code, name, short_name, status, settle_method, tax_pct) VALUES (?, ?, ?, 'ACTIVE', 'MONTHLY', 13) RETURNING id",
                Long.class, "ITPS2" + s, "IT 辅料厂" + s + "有限公司", "IT 辅料厂" + s);
        PurchaseCreateReq req = poReq(f, "1000", null);
        req.setSupplierId(otherSupplier);
        long poOther = purchaseOrderService.create(req).id();
        purchaseOrderService.act(poOther, "submit", new DocActionReq(0, null));
        TestIdentity.asAuditor(jdbcTemplate, () -> purchaseOrderService.act(poOther, "audit", new DocActionReq(1, null)));

        receive(f, poM, "1050");
        assertThat(purchaseOrderService.detail(poM).getItems().getFirst().getOffsetOutQty()).isZero();
        assertThat(purchaseOrderService.detail(poOther).getItems().getFirst().getOffsetInQty()).isZero();
        assertThat(purchaseOrderService.detail(poF2).getItems().getFirst().getOffsetInQty()).isEqualByComparingTo("50");
        assertThat(offsetMismatches()).isEmpty();
    }

    /**
     * §8-6：两张多收的入库单同时过账、互相冲：都成功（按 id 顺序锁，谁也不等谁），数对得上。
     * 先过的那张冲给另一张，后过的把冲来的还回去，两张多收的各 50 都冲给第三张（它在多收以前就审核了）
     */
    @Test
    void concurrentOverReceipts_bothSucceed_andBooksBalance() throws Exception {
        Fixture f = fixture(null);
        long po1 = approvedStockPo(f, "1000", null);
        long po2 = approvedStockPo(f, "1000", null);
        long po3 = approvedStockPo(f, "1000", null);
        long d1 = invDocService.fromSource(BizType.PURCHASE_ORDER, po1, stockReq(f, po1, InvDocType.PURCHASE_IN, "1050")).id();
        long d2 = invDocService.fromSource(BizType.PURCHASE_ORDER, po2, stockReq(f, po2, InvDocType.PURCHASE_IN, "1050")).id();
        TestIdentity.auditorOf(jdbcTemplate, f.user);
        var pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            java.util.function.Function<Long, java.util.concurrent.Future<?>> audit = doc -> pool.submit(() -> {
                loginAs(f.user);
                try {
                    start.await();
                    TestIdentity.asAuditor(jdbcTemplate, () -> invDocService.act(doc, "audit", new DocActionReq(0, null)));
                    return null;
                } finally {
                    TestIdentity.clear();
                }
            });
            var one = audit.apply(d1);
            var two = audit.apply(d2);
            start.countDown();
            one.get(20, TimeUnit.SECONDS);
            two.get(20, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(purchaseOrderService.detail(po1).getItems().getFirst().getOffsetOutQty()).isEqualByComparingTo("50");
        assertThat(purchaseOrderService.detail(po2).getItems().getFirst().getOffsetOutQty()).isEqualByComparingTo("50");
        assertThat(purchaseOrderService.detail(po3).getItems().getFirst().getOffsetInQty()).isEqualByComparingTo("100");
        assertThat(purchaseOrderService.detail(po1).getItems().getFirst().getOffsetInQty()).isZero();
        assertThat(purchaseOrderService.detail(po2).getItems().getFirst().getOffsetInQty()).isZero();
        assertThat(transit(f)).isEqualByComparingTo("900");
        assertThat(offsetMismatches()).isEmpty();
    }

    /** 物料库存页的在途（库存单位，所有仓合计） */
    /**
     * 报表（RFC 019 §3）：采购到货及时率按采购行。三张单：交期前到齐（准时）、到齐比交期晚 3 天、交期过了 2 天还没到
     * → 准时 1、逾期 2、及时率 33.3%、平均晚 2.5 天。呆滞料按最后一次出入库：这个仓的流水改到 200 天前，90 天算呆滞就列出来，365 天不列
     */
    @Test
    void reportsPurchasePerfAndStale() {
        Fixture f = fixture(null);
        LocalDate today = LocalDate.now();
        long onTime = approvedStockPo(f, "100", today.plusDays(5));
        receive(f, onTime, "100");
        long late = approvedStockPo(f, "100", today.plusDays(5));
        receive(f, late, "100");
        long missing = approvedStockPo(f, "50", today.plusDays(5));
        jdbcTemplate.update("UPDATE pur_order_item SET line_due_date = ? WHERE purchase_order_id = ?", today.plusDays(5), onTime);
        jdbcTemplate.update("UPDATE pur_order_item SET line_due_date = ? WHERE purchase_order_id = ?", today.minusDays(3), late);
        jdbcTemplate.update("UPDATE pur_order_item SET line_due_date = ? WHERE purchase_order_id = ?", today.minusDays(2), missing);

        String code = jdbcTemplate.queryForObject("SELECT code FROM sup_supplier WHERE id = ?", String.class, f.supplier());
        com.lingmao.scm.module.board.dto.PerfQuery q = new com.lingmao.scm.module.board.dto.PerfQuery();
        q.setFrom(today.minusDays(10));
        q.setTo(today.plusDays(10));
        q.setKeyword(code);
        var perf = reportService.purchasePerf(q);
        assertThat(perf.rows()).singleElement().satisfies(r -> {
            assertThat(r.getOnTimeCount()).isEqualTo(1);
            assertThat(r.getLateCount()).isEqualTo(2);
            assertThat(r.getOnTimeRate()).isEqualByComparingTo("33.3");
            assertThat(r.getAvgLateDays()).isEqualByComparingTo("2.5");
        });
        assertThat(perf.total().getLineCount()).isEqualTo(3);
        // 到了又全退回去的不算到齐（agy T-e19e38 #2）：交期没到，既不算准时也不算逾期，准时还是 1 张
        long returned = approvedStockPo(f, "100", today.plusDays(5));
        receive(f, returned, "100");
        postFromPo(returned, stockReq(f, returned, InvDocType.PURCHASE_RETURN, "100"));
        jdbcTemplate.update("UPDATE pur_order_item SET line_due_date = ? WHERE purchase_order_id = ?", today.plusDays(5), returned);
        assertThat(reportService.purchasePerf(q).rows()).singleElement().satisfies(r -> assertThat(r.getOnTimeCount()).isEqualTo(1));

        // 每天的货期预警（钉钉，RFC 019 §4）：采购员名下到料逾期的行，到齐了的（late 已收齐）不算；预计到货没有用交期（和待到料一样）
        jdbcTemplate.update("UPDATE pur_order_item SET expect_date = NULL WHERE purchase_order_id = ?", missing);
        long buyer = jdbcTemplate.queryForObject(
                "INSERT INTO sys_user (username, password, nickname, dingtalk_user_id) VALUES (?, 'x', '采购', 'it-ding') RETURNING id",
                Long.class, "it-buyer-" + code);
        jdbcTemplate.update("UPDATE pur_order SET buyer_id = ? WHERE id IN (?, ?, ?)", buyer, onTime, late, missing);
        assertThat(dueWarningMapper.selectArrival(today)).filteredOn(d -> d.userId() == buyer).singleElement()
                .satisfies(d -> assertThat(d.late()).isEqualTo(1));
        jdbcTemplate.update("UPDATE sys_user SET product_lines='{GENERAL}' WHERE id=?", buyer);
        assertThat(dueWarningMapper.selectArrival(today)).noneMatch(d -> d.userId() == buyer);
        long allBusinessRole = jdbcTemplate.queryForObject(
                "INSERT INTO sys_role(code,name,all_business) VALUES (?, '采购预警全业务', true) RETURNING id", Long.class,
                "rfc024_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        try {
            jdbcTemplate.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)", buyer, allBusinessRole);
            assertThat(dueWarningMapper.selectArrival(today)).filteredOn(d -> d.userId() == buyer).singleElement()
                    .satisfies(d -> assertThat(d.late()).isEqualTo(1));
            jdbcTemplate.update("UPDATE sys_role SET all_business=false WHERE id=?", allBusinessRole);
            assertThat(dueWarningMapper.selectArrival(today)).noneMatch(d -> d.userId() == buyer);
            jdbcTemplate.update("UPDATE sys_role SET all_business=true,status=0 WHERE id=?", allBusinessRole);
            assertThat(dueWarningMapper.selectArrival(today)).noneMatch(d -> d.userId() == buyer);
        } finally {
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE role_id=?", allBusinessRole);
            jdbcTemplate.update("DELETE FROM sys_role WHERE id=?", allBusinessRole);
        }

        jdbcTemplate.update("UPDATE inv_stock_log SET biz_date = ? WHERE warehouse_id = ?", today.minusDays(200), f.warehouse());
        com.lingmao.scm.module.board.dto.StaleMaterialQuery sq = new com.lingmao.scm.module.board.dto.StaleMaterialQuery();
        sq.setDays(90);
        sq.setWarehouseId(f.warehouse());
        assertThat(reportService.staleMaterials(sq).getList()).isNotEmpty().allSatisfy(r -> {
            assertThat(r.getIdleDays()).isEqualTo(200);
            assertThat(r.getQty()).isPositive();
            assertThat(r.getSkuCode()).isNotBlank();
        });
        sq.setDays(365);
        assertThat(reportService.staleMaterials(sq).getList()).isEmpty();
    }

    private BigDecimal transit(Fixture f) {
        return transitByWarehouse(f).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private java.util.Map<Long, BigDecimal> transitByWarehouse(Fixture f) {
        return supplyService.materialSupply(List.of(f.sku)).getFirst().transits().stream().filter(t -> t.qty().signum() > 0)
                .collect(java.util.stream.Collectors.toMap(SkuSupplyVO.Transit::warehouseId, SkuSupplyVO.Transit::qty));
    }

    /** 待到料里这家供应商的未入库合计 */
    private BigDecimal pendingOfSupplier(Fixture f) {
        PendingArrivalQuery q = new PendingArrivalQuery();
        q.setSupplierId(f.supplier);
        return purchaseOrderService.pendingItems(q).getList().stream().map(PendingArrivalRowVO::getPendingQty)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private long offsetLogs(long poId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM biz_doc_log WHERE doc_type = 'PURCHASE_ORDER' AND doc_id = ? AND action = 'offset'",
                Long.class, poId);
    }

    /** 冲抵表的合计和采购行上的两列对不上的行 */
    private List<Long> offsetMismatches() {
        return jdbcTemplate.queryForList("""
                SELECT i.id FROM pur_order_item i
                LEFT JOIN (SELECT to_item_id, SUM(qty) AS q FROM pur_over_offset GROUP BY to_item_id) a ON a.to_item_id = i.id
                LEFT JOIN (SELECT from_item_id, SUM(qty) AS q FROM pur_over_offset GROUP BY from_item_id) b ON b.from_item_id = i.id
                WHERE i.offset_in_qty <> COALESCE(a.q, 0) OR i.offset_out_qty <> COALESCE(b.q, 0)""", Long.class);
    }

    // ---------- 造数 ----------

    record Fixture(long company, long user, long warehouse, long supplier, long style, long skuM, long skuL, long material,
                   long sku, String skuCode) {
    }

    /** 主体、采购员（默认主体）、物料仓、合作中的供应商、一个款（一色两码）、一种面料（一个 SKU）、生效的生产 BOM（1.5 米 / 件） */
    private Fixture fixture(BigDecimal safetyStock) {
        String s = String.valueOf(ThreadLocalRandom.current().nextInt(100_000, 1_000_000));
        long company = jdbcTemplate.queryForObject("INSERT INTO bas_company (code, name, short_name) VALUES (?, ?, ?) RETURNING id",
                Long.class, "P" + s.substring(1), "IT 采购主体" + s, "IT 采购主体" + s);
        long user = jdbcTemplate.queryForObject(
                "INSERT INTO sys_user (username, password, nickname, default_company_id) VALUES (?, 'x', ?, ?) RETURNING id",
                Long.class, "it-pur-" + s, "IT 采购" + s, company);
        long warehouse = jdbcTemplate.queryForObject("INSERT INTO bas_warehouse (code, name, type) VALUES (?, ?, 'MATERIAL') RETURNING id",
                Long.class, "ITPW" + s, "IT 物料仓" + s);
        long supplier = jdbcTemplate.queryForObject("""
                INSERT INTO sup_supplier (code, name, short_name, status, settle_method, tax_pct)
                VALUES (?, ?, ?, 'ACTIVE', 'MONTHLY', 13) RETURNING id""", Long.class, "ITPS" + s, "IT 面料厂" + s + "有限公司", "IT 面料厂" + s);
        long sizeGroup = jdbcTemplate.queryForObject("INSERT INTO bas_size_group (name, base_size) VALUES (?, 'M') RETURNING id",
                Long.class, "IT 采购尺码" + s);
        jdbcTemplate.update("INSERT INTO bas_size_group_item (size_group_id, seq, size_code) VALUES (?, 1, 'M'), (?, 2, 'L')",
                sizeGroup, sizeGroup);
        long category = jdbcTemplate.queryForObject("INSERT INTO bas_category (name, level) VALUES (?, 1) RETURNING id", Long.class,
                "IT 采购品类" + s);
        String styleCode = "ITPU" + s;
        long style = jdbcTemplate.queryForObject("""
                INSERT INTO sty_style (code, name, style_class, brand, category_id, year, season, source, size_group_id, tag_price, status)
                VALUES (?, 'IT 采购款', 'FS', 'IT', ?, 2026, 'AUTUMN', 'OWN', ?, 299, 'ENABLED') RETURNING id""",
                Long.class, styleCode, category, sizeGroup);
        long color = TestColors.insert(jdbcTemplate, "IT 采购色" + s);
        jdbcTemplate.update("INSERT INTO sty_style_color (style_id, color_id, seq) VALUES (?, ?, 1)", style, color);
        long skuM = jdbcTemplate.queryForObject("INSERT INTO sty_style_sku (style_id, code, color_id, size_code) VALUES (?, ?, ?, 'M') RETURNING id",
                Long.class, style, styleCode + "-A-M", color);
        long skuL = jdbcTemplate.queryForObject("INSERT INTO sty_style_sku (style_id, code, color_id, size_code) VALUES (?, ?, ?, 'L') RETURNING id",
                Long.class, style, styleCode + "-A-L", color);
        long materialCategory = jdbcTemplate.queryForObject(
                "INSERT INTO bas_material_category (name, level) VALUES (?, 1) RETURNING id", Long.class, "IT 采购物料分类" + s);
        long material = jdbcTemplate.queryForObject("""
                INSERT INTO bas_material (code, name, category_id, material_type, stock_unit, purchase_unit, reserve_pct,
                                          default_supplier_id, ref_price)
                VALUES (?, 'IT 采购面料', ?, 'FABRIC', 'METER', 'METER', 0, ?, 20) RETURNING id""",
                Long.class, "ITPM" + s, materialCategory, supplier);
        String skuCode = "ITPM" + s + "-A";
        long sku = jdbcTemplate.queryForObject(
                "INSERT INTO bas_material_sku (material_id, code, color_id, safety_stock) VALUES (?, ?, ?, ?) RETURNING id",
                Long.class, material, skuCode, color, safetyStock);
        long pack = jdbcTemplate.queryForObject(
                "INSERT INTO tp_tech_pack (style_id, stage, version, status) VALUES (?, 'PROD', 1, 'EFFECTIVE') RETURNING id",
                Long.class, style);
        long item = jdbcTemplate.queryForObject("""
                INSERT INTO tp_bom_item (tech_pack_id, seq, part, material_id, sku_mode, usage_qty, unit, supplier_id)
                VALUES (?, 1, '大身', ?, 'BY_COLOR', 1.5, 'METER', ?) RETURNING id""", Long.class, pack, material, supplier);
        jdbcTemplate.update("INSERT INTO tp_bom_item_sku (bom_item_id, color_id, material_sku_id) VALUES (?, ?, ?)", item, color, sku);
        TestIdentity.grant(jdbcTemplate, user, PERMS);
        TestIdentity.company(company);
        loginAs(user);
        return new Fixture(company, user, warehouse, supplier, style, skuM, skuL, material, sku, skuCode);
    }

    /** 已审核的订单：M 60 件、L 40 件 */
    private long approvedOrder(Fixture f, LocalDate commitDate) {
        OrderCreateReq req = new OrderCreateReq();
        req.setCompanyId(f.company);
        req.setOrderType("FIRST");
        req.setOrderDate(LocalDate.now());
        req.setRequiredDate(commitDate);
        req.setSalesId(f.user);
        req.setMerchId(f.user);
        req.setCurrency("CNY");
        req.setItems(List.of(orderItem(f.skuM, 60), orderItem(f.skuL, 40)));
        long id = orderService.create(req).id();
        orderService.act(id, "submit", new DocActionReq(0, null));
        TestIdentity.asAuditor(jdbcTemplate, () -> orderService.audit(id, new OrderAuditReq(1, commitDate)));
        return id;
    }

    private static OrderItemReq orderItem(long skuId, int qty) {
        OrderItemReq i = new OrderItemReq();
        i.setStyleSkuId(skuId);
        i.setQty(qty);
        i.setPrice(new BigDecimal("89"));
        return i;
    }

    private PurchaseCreateReq poReq(Fixture f, String qty, LocalDate expectDate) {
        PurchaseCreateReq req = new PurchaseCreateReq();
        req.setCompanyId(f.company);
        req.setSupplierId(f.supplier);
        req.setPurchaseType(PurchaseType.STOCK);
        req.setProductLine("APPAREL");
        req.setBuyerId(f.user);
        req.setOrderDate(LocalDate.now());
        req.setWarehouseId(f.warehouse);
        req.setSettleMethod("MONTHLY");
        req.setTaxPct(new BigDecimal("13"));
        PurchaseItemReq i = new PurchaseItemReq();
        i.setMaterialSkuId(f.sku);
        i.setQty(new BigDecimal(qty));
        i.setExpectDate(expectDate);
        req.setItems(List.of(i));
        return req;
    }

    /** 已审核的备货采购单（单价按物料参考单价 20） */
    private long approvedStockPo(Fixture f, String qty, LocalDate expectDate) {
        return approvedStockPo(f, qty, expectDate, f.warehouse);
    }

    private long approvedStockPo(Fixture f, String qty, LocalDate expectDate, long warehouseId) {
        PurchaseCreateReq req = poReq(f, qty, expectDate);
        req.setWarehouseId(warehouseId);
        long id = purchaseOrderService.create(req).id();
        purchaseOrderService.act(id, "submit", new DocActionReq(0, null));
        TestIdentity.asAuditor(jdbcTemplate, () -> purchaseOrderService.act(id, "audit", new DocActionReq(1, null)));
        return id;
    }

    /** 详情原样存回，只改第一行的数量 */
    private static PurchaseSaveReq saveReq(PurchaseDetailVO d, String qty) {
        PurchaseSaveReq req = new PurchaseSaveReq();
        req.setVersion(d.getVersion());
        req.setCompanyId(d.getCompanyId());
        req.setSupplierId(d.getSupplierId());
        req.setPurchaseType(PurchaseType.valueOf(d.getPurchaseType()));
        req.setProductLine(d.getProductLine());
        req.setBuyerId(d.getBuyerId());
        req.setOrderDate(d.getOrderDate());
        req.setDeliveryDate(d.getDeliveryDate());
        req.setWarehouseId(d.getWarehouseId());
        req.setSettleMethod(d.getSettleMethod());
        req.setTaxPct(d.getTaxPct());
        req.setItems(d.getItems().stream().map(i -> {
            PurchaseItemReq r = new PurchaseItemReq();
            r.setCalcItemId(i.getCalcItemId());
            r.setMaterialSkuId(i.getMaterialSkuId());
            r.setQty(new BigDecimal(qty));
            r.setPrice(i.getPrice());
            return r;
        }).toList());
        return req;
    }

    /** 到货入库并马上过账（数量按采购单位） */
    private void receive(Fixture f, long poId, String qty) {
        postFromPo(poId, stockReq(f, poId, InvDocType.PURCHASE_IN, qty));
    }

    /** 由采购单建入库 / 退货单，换审核人过账（自己建的单不能自己审，甲方 11-21 答 Q10），返回单据 id */
    private long postFromPo(long poId, InvDocFromSourceReq req) {
        return post(invDocService.fromSource(BizType.PURCHASE_ORDER, poId, req)).id();
    }

    private com.lingmao.scm.module.inventory.dto.InvDocCreatedVO post(com.lingmao.scm.module.inventory.dto.InvDocCreatedVO doc) {
        TestIdentity.asAuditor(jdbcTemplate, () -> invDocService.act(doc.id(), "audit", new DocActionReq(doc.version(), null)));
        return doc;
    }

    private InvDocFromSourceReq stockReq(Fixture f, long poId, InvDocType type, String qty) {
        long line = purchaseOrderService.detail(poId).getItems().getFirst().getId();
        InvDocFromSourceReq req = new InvDocFromSourceReq();
        req.setClientActionId(java.util.UUID.randomUUID());
        req.setDocType(type);
        InvDocFromSourceReq.Item i = new InvDocFromSourceReq.Item();
        i.setSourceItemId(line);
        i.setMaterialSkuId(f.sku);
        i.setQty(new BigDecimal(qty));
        req.setItems(List.of(i));
        return req;
    }

    private InvDocFromSourceReq splitStockReq(Fixture f, long poId, InvDocType type, String... quantities) {
        InvDocFromSourceReq req = stockReq(f, poId, type, quantities[0]);
        long sourceItem = req.getItems().getFirst().getSourceItemId();
        List<InvDocFromSourceReq.Item> items = new ArrayList<>();
        for (int n = 0; n < quantities.length; n++) {
            InvDocFromSourceReq.Item item = new InvDocFromSourceReq.Item();
            item.setSourceItemId(sourceItem);
            item.setMaterialSkuId(f.sku);
            item.setQty(new BigDecimal(quantities[n]));
            item.setDyeLot("LOT-" + (n + 1));
            item.setRolls(n + 1);
            items.add(item);
        }
        req.setItems(items);
        return req;
    }

    /** 按详情保存拆行；已有行保留 id，超出原行数的拆行是新行，数量按采购单位发 purchaseQty。 */
    private static InvDocSaveReq splitSaveReq(InvDocDetailVO detail, String... quantities) {
        InvDocSaveReq req = new InvDocSaveReq();
        req.setCompanyId(detail.getCompanyId());
        req.setVersion(detail.getVersion());
        req.setDocDate(detail.getDocDate());
        req.setFromWarehouseId(detail.getFromWarehouseId());
        req.setToWarehouseId(detail.getToWarehouseId());
        req.setReason(detail.getReason());
        req.setSupplierDeliveryNo(detail.getSupplierDeliveryNo());
        req.setLogisticsNo(detail.getLogisticsNo());
        req.setRemark(detail.getRemark());
        List<InvDocItemReq> items = new ArrayList<>();
        for (int n = 0; n < quantities.length; n++) {
            InvDocItemReq item = new InvDocItemReq();
            if (n < detail.getItems().size()) {
                item.setId(detail.getItems().get(n).getId());
            }
            item.setSourceItemId(detail.getItems().getFirst().getSourceItemId());
            item.setMaterialSkuId(detail.getItems().getFirst().getMaterialSkuId());
            item.setPurchaseQty(new BigDecimal(quantities[n]));
            item.setDyeLot("LOT-" + (n + 1));
            item.setRolls(n + 1);
            items.add(item);
        }
        req.setItems(items);
        return req;
    }

    private void assertReceiptTotals(Fixture f, long po, String received, String returned, String stock) {
        PurchaseItemVO item = purchaseOrderService.detail(po).getItems().getFirst();
        assertThat(item.getReceivedQty()).isEqualByComparingTo(received);
        assertThat(item.getReturnedQty()).isEqualByComparingTo(returned);
        assertThat(jdbcTemplate.queryForObject("SELECT COALESCE(SUM(qty), 0) FROM inv_stock WHERE warehouse_id=? AND material_sku_id=?",
                BigDecimal.class, f.warehouse, f.sku)).isEqualByComparingTo(stock);
    }

    private long stockLogCount(long doc) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inv_stock_log WHERE inv_doc_id=?", Long.class, doc);
    }

    private ReorderRowVO reorderRow(Fixture f) {
        return supplyService.reorderItems().stream().filter(x -> x.getMaterialSkuId().equals(f.sku)).findFirst().orElseThrow();
    }
}
