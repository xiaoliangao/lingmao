package com.lingmao.scm.module.inventory.service.impl;

import com.lingmao.scm.common.doc.DocStatus;
import com.lingmao.scm.common.excel.Excel;
import com.lingmao.scm.common.excel.ImportError;
import com.lingmao.scm.common.excel.ImportPreviewRow;
import com.lingmao.scm.common.excel.ImportSource;
import com.lingmao.scm.common.excel.ImportTableForm;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.seq.SerialNoGenerator;
import com.lingmao.scm.module.basic.service.CompanyService;
import com.lingmao.scm.module.basic.service.MaterialCategoryService;
import com.lingmao.scm.module.basic.dto.MaterialSkuBrief;
import com.lingmao.scm.module.basic.service.MaterialService;
import com.lingmao.scm.module.basic.service.WarehouseService;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.biz.service.DocHeaderService;
import com.lingmao.scm.module.biz.service.DocLogService;
import com.lingmao.scm.module.biz.service.SelfAudit;
import com.lingmao.scm.module.inventory.dto.CountCreateReq;
import com.lingmao.scm.module.inventory.dto.CountOpenWarehouseVO;
import com.lingmao.scm.module.inventory.dto.CountSaveReq;
import com.lingmao.scm.module.inventory.entity.CountPurpose;
import com.lingmao.scm.module.inventory.entity.CountScope;
import com.lingmao.scm.module.inventory.entity.InvCount;
import com.lingmao.scm.module.inventory.entity.InvCountItem;
import com.lingmao.scm.module.inventory.entity.StockChangeType;
import com.lingmao.scm.module.inventory.entity.Stock;
import com.lingmao.scm.module.inventory.mapper.InvCountCategoryMapper;
import com.lingmao.scm.module.inventory.mapper.InvCountItemMapper;
import com.lingmao.scm.module.inventory.mapper.InvCountMapper;
import com.lingmao.scm.module.inventory.mapper.StockLogMapper;
import com.lingmao.scm.module.inventory.mapper.StockMapper;
import com.lingmao.scm.module.system.entity.RoleDataScope;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.module.system.service.UserService;
import com.lingmao.scm.security.LoginUser;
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

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 物料盘点单（docs/api/04 §3.5、PRD §6.6.8） */
@ExtendWith(MockitoExtension.class)
class CountServiceImplTest {

    @Mock
    private InvCountMapper countMapper;
    @Mock
    private InvCountItemMapper itemMapper;
    @Mock
    private InvCountCategoryMapper categoryMapper;
    @Mock
    private StockMapper stockMapper;
    @Mock
    private StockLogMapper stockLogMapper;
    @Mock
    private StockLedger ledger;
    @Mock
    private DictDataService dicts;
    @Mock
    private MaterialService materialService;
    @Mock
    private MaterialCategoryService materialCategoryService;
    @Mock
    private WarehouseService warehouseService;
    @Mock
    private CompanyService companyService;
    @Mock
    private UserService userService;
    @Mock
    private DocHeaderService docHeaderService;
    @Mock
    private DocLogService docLogService;
    @Mock
    private AttachmentService attachmentService;
    @Mock
    private SerialNoGenerator serialNoGenerator;

    private CountServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new CountServiceImpl(countMapper, itemMapper, categoryMapper, stockMapper, stockLogMapper, ledger, new CountExcel(dicts),
                materialService, materialCategoryService, warehouseService, companyService, userService, docHeaderService,
                docLogService, attachmentService, serialNoGenerator, Clock.systemDefaultZone(), com.lingmao.scm.DirectFileImports.INSTANCE);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new LoginUser(1L, "jti"), null, List.of()));
    }

    @AfterEach
    void logout() {
        SecurityContextHolder.clearContext();
    }

    /** 规则（PRD §6.6.8、§10）：期初录入只能手选物料（发全部、按分类 400），什么都不查不建 */
    @Test
    void create_openingMustBePicked() {
        CountCreateReq req = new CountCreateReq();
        req.setPurpose(CountPurpose.OPENING);
        req.setScope(CountScope.ALL);

        assertThatThrownBy(() -> service.create(req))
                .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(400))
                .hasMessage("期初录入只能手选物料");
        verifyNoInteractions(countMapper, stockMapper);
    }

    /** 规则（docs/api/04 §3.5.8）：提交时实盘数都要填，没填的有几行就说几行 */
    @Test
    void submit_needsEveryRowCounted() {
        InvCount count = count(DocStatus.DRAFT, CountPurpose.DAILY);
        when(countMapper.selectById(7L)).thenReturn(count);
        when(countMapper.lockById(7L)).thenReturn(count);
        when(itemMapper.selectByCount(7L)).thenReturn(List.of(item(1, "5", "5"), item(2, "3", null), item(3, "0", null)));

        assertThatThrownBy(() -> service.act(7L, "submit", new DocActionReq(0, null)))
                .isInstanceOf(BizException.class).hasMessage("还有 2 行没填实盘数");
        verify(countMapper, never()).update(any(), any());
    }

    /** 取账面以后一进一出、数量回到原值，也算有过进出：拦下来要重数，不能只比数量 */
    @Test
    void submit_rejectsMovementRevisionEvenWhenQtySame() {
        InvCount c = count(DocStatus.DRAFT, CountPurpose.DAILY);
        InvCountItem i = item(1, "5", "5"); i.setBookRevision(10L);
        Stock now = new Stock(); now.setQty(new BigDecimal("5")); now.setMovementRevision(12L);
        when(countMapper.selectById(7L)).thenReturn(c);
        when(countMapper.lockById(7L)).thenReturn(c);
        when(itemMapper.selectByCount(7L)).thenReturn(List.of(i));
        when(ledger.lockBalances(3L, List.of(11L))).thenReturn(Map.of(11L, now));
        MaterialSkuBrief brief = new MaterialSkuBrief();
        brief.setSkuCode("KQ-001");
        when(materialService.skuBriefs(List.of(11L))).thenReturn(Map.of(11L, brief));
        assertThatThrownBy(() -> service.act(7L, "submit", new DocActionReq(0, null)))
                .isInstanceOf(BizException.class).hasMessageContaining("第 1 行 KQ-001 取账面以后有过进出")
                .extracting("code").isEqualTo(1002);
        verify(countMapper, never()).update(any(), any());
    }

    /**
     * 规则（PRD §6.6.8 规则 1）：调整量 = 实盘 − 账面（快照），差异是 0 的行不动库存；日常盘点记盘盈、盘亏，期初录入记期初
     */
    @Test
    void posting_adjustsByDifference() {
        List<InvCountItem> items = List.of(item(1, "5", "7.5"), item(2, "3", "3"), item(3, "10", "4"));

        assertThat(CountServiceImpl.posting(count(DocStatus.PENDING, CountPurpose.DAILY), items).moves())
                .extracting(StockLedger.Move::seq, StockLedger.Move::delta, StockLedger.Move::changeType, StockLedger.Move::countItemId)
                .containsExactly(tuple(1, new BigDecimal("2.5"), StockChangeType.COUNT_GAIN, 101L),
                        tuple(3, new BigDecimal("-6"), StockChangeType.COUNT_LOSS, 103L));
        assertThat(CountServiceImpl.posting(count(DocStatus.PENDING, CountPurpose.OPENING), List.of(item(1, "0", "12"))).moves())
                .extracting(StockLedger.Move::changeType).containsExactly(StockChangeType.OPENING);
    }

    /** 规则（PRD §6.6.8 规则 5）：反审核会回到草稿，这个仓已经开了另一张没审核的盘点单就不行（1000，说出是哪张），库存不动 */
    @Test
    void unaudit_blockedByAnotherOpenCount() {
        when(countMapper.selectById(7L)).thenReturn(count(DocStatus.APPROVED, CountPurpose.DAILY));
        when(countMapper.selectOpen()).thenReturn(List.of(new CountOpenWarehouseVO(3L, 8L, "PD202611170002", "DRAFT")));

        assertThatThrownBy(() -> service.act(7L, "unaudit", new DocActionReq(2, null)))
                .isInstanceOf(BizException.class).hasMessageContaining("PD202611170002");
        verifyNoInteractions(ledger);
    }

    /** 规则（甲方 11-21 答 Q10）：自己建的盘点单自己审不了、也驳回不了（要退回用撤回）；库存不动，状态不改 */
    @Test
    void auditOrReject_ownCount_rejected() {
        when(countMapper.selectById(7L)).thenReturn(count(DocStatus.PENDING, CountPurpose.DAILY));

        assertThatThrownBy(() -> service.act(7L, "audit", new DocActionReq(1, null)))
                .isInstanceOf(BizException.class).hasMessage(SelfAudit.MESSAGE);
        assertThatThrownBy(() -> service.act(7L, "reject", new DocActionReq(1, "数不对")))
                .isInstanceOf(BizException.class).hasMessage(SelfAudit.REJECT_MESSAGE);
        verifyNoInteractions(ledger);
        verify(countMapper, never()).update(any(), any());
    }

    /**
     * 规则（用户 11-21 定，PRD §3.2）：本人范围的人看不到别人建的盘点单；角色勾了"审核不受数据范围限制"又有审核权限，
     * 待审核的看得到，但只能审：改附件（checkEditable）、撤回这些照旧 404；草稿看不到
     */
    @Test
    void auditAnyScope_seesPendingOnlyForAudit() {
        when(countMapper.selectById(7L)).thenReturn(count(DocStatus.PENDING, CountPurpose.DAILY));   // 1 号建、1 号盘
        loginAs(2L, "inventory:count:audit", "inventory:count:submit");
        assertThatThrownBy(() -> service.checkVisible(7L)).isInstanceOf(BizException.class).extracting("code").isEqualTo(404);

        loginAs(2L, "inventory:count:audit", "inventory:count:submit", RoleDataScope.AUDIT_ANY_AUTHORITY);
        service.checkVisible(7L);
        assertThatThrownBy(() -> service.checkEditable(7L)).isInstanceOf(BizException.class).extracting("code").isEqualTo(404);
        assertThatThrownBy(() -> service.act(7L, "withdraw", new DocActionReq(0, null)))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(404);
        assertThatThrownBy(() -> service.importSheet(7L, null)).isInstanceOf(BizException.class).extracting("code").isEqualTo(404);
        when(countMapper.lockById(7L)).thenReturn(count(DocStatus.PENDING, CountPurpose.DAILY));
        CountSaveReq save = new CountSaveReq();
        save.setVersion(0);
        assertThatThrownBy(() -> service.update(7L, save)).as("改草稿的锁不放例外").isInstanceOf(BizException.class)
                .extracting("code").isEqualTo(404);

        when(countMapper.selectById(7L)).thenReturn(count(DocStatus.DRAFT, CountPurpose.DAILY));
        assertThatThrownBy(() -> service.checkVisible(7L)).isInstanceOf(BizException.class).extracting("code").isEqualTo(404);
        verify(countMapper, never()).update(any(), any());
    }

    /** 规则：改附件前的检查也要核对页面主体（和看详情一样），不一致 403 */
    @Test
    void checkEditable_checksCompany() {
        InvCount c = count(DocStatus.APPROVED, CountPurpose.DAILY);
        c.setCompanyId(5L);
        when(countMapper.selectById(7L)).thenReturn(c);
        com.lingmao.scm.TestIdentity.company(6L);
        try {
            assertThatThrownBy(() -> service.checkEditable(7L)).isInstanceOf(BizException.class).extracting("code").isEqualTo(403);
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void oldSheetRejectedAfterRefreshForFileAndEditedPreview() {
        InvCount count = count(DocStatus.DRAFT, CountPurpose.DAILY);
        count.setCompanyId(1L);
        InvCountItem item = item(1, "120", "120");
        item.setBookRevision(4L);
        MaterialSkuBrief sku = new MaterialSkuBrief();
        sku.setSkuCode("A");
        sku.setStockUnit("米");
        CountExcel exporter = new CountExcel(dicts);
        var file = new MockMultipartFile("file", "盘点表.xlsx", Excel.CONTENT_TYPE,
                exporter.sheet(count, List.of(item), Map.of(11L, sku)));
        when(countMapper.selectById(7L)).thenReturn(count);
        when(countMapper.lockById(7L)).thenReturn(count);
        when(itemMapper.selectByCount(7L)).thenReturn(List.of(item));
        when(materialService.skuIdsByCodes(any())).thenReturn(Map.of("A", 11L));
        Stock stock = new Stock();
        stock.setMaterialSkuId(11L);
        stock.setQty(new BigDecimal("120"));
        stock.setMovementRevision(4L);
        when(stockMapper.selectBySkus(org.mockito.ArgumentMatchers.eq(3L), any())).thenReturn(List.of(stock));
        when(ledger.lockBalances(3L, List.of(11L))).thenReturn(Map.of(11L, stock));
        var preview = service.importSheetPreview(7L, ImportSource.preview(file, null));
        assertThat(preview.errors()).isEmpty();
        var rows = preview.sheets().getFirst().rows();
        String token = rows.getFirst().cells().get(CountExcel.SNAPSHOT);
        assertThat(CountExcel.matches(token, count, item)).isTrue();
        count.setWarehouseId(9L);
        assertThat(CountExcel.matches(token, count, item)).isFalse();
        count.setWarehouseId(3L);
        count.setId(8L);
        assertThat(CountExcel.matches(token, count, item)).isFalse();
        count.setId(7L);

        // 出入相抵，账面数量没变。刷新前和刷新后都不能写回旧计数。
        stock.setMovementRevision(6L);
        assertThat(service.importSheetPreview(7L, ImportSource.preview(file, null)).errors())
                .singleElement().satisfies(e -> assertThat(e.message()).contains("重数"));
        item.setBookRevision(6L);
        item.setCountedQty(null);
        assertRejected(ImportSource.file(file), "重数");
        assertRejected(edited(rows), "重数");
        assertRejected(edited(List.of(new ImportPreviewRow(2, Map.of("SKU 码", "A", "实盘数", "120")))), "重新导出");
        verify(itemMapper, never()).update(any(InvCountItem.class), any());
        verify(countMapper, never()).update(any(), any());
    }

    @Test
    void openingKeepsOriginalColumnsAndAcceptsOldCounts() {
        InvCount count = count(DocStatus.DRAFT, CountPurpose.OPENING);
        MaterialSkuBrief sku = new MaterialSkuBrief();
        sku.setSkuCode("A");
        sku.setStockUnit("米");
        CountExcel exporter = new CountExcel(dicts);
        var file = new MockMultipartFile("file", "期初.xlsx", Excel.CONTENT_TYPE,
                exporter.sheet(count, List.of(item(1, "0", "120")), Map.of(11L, sku)));
        var data = exporter.read(ImportSource.file(file), CountPurpose.OPENING).dataOrThrow();
        assertThat(data).singleElement().satisfies(row -> {
            assertThat(row.getSnapshot()).isNull();
            assertThat(row.getCountedQty()).isEqualByComparingTo("120");
        });
    }

    private void assertRejected(ImportSource source, String hint) {
        assertThatThrownBy(() -> service.importSheet(7L, source)).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.getCode()).isEqualTo(1003);
            assertThat((List<?>) e.getData()).singleElement().isInstanceOfSatisfying(ImportError.class, error -> {
                assertThat(error.row()).isEqualTo(2);
                assertThat(error.message()).contains(hint);
            });
        });
    }

    private ImportSource edited(List<ImportPreviewRow> rows) {
        return ImportSource.table(new ImportTableForm(List.of(new ImportTableForm.Sheet(null, rows)), Map.of()));
    }

    private static void loginAs(long userId, String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new LoginUser(userId, "jti"), null, java.util.Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    }

    private static InvCount count(DocStatus status, CountPurpose purpose) {
        InvCount c = new InvCount();
        c.setId(7L);
        c.setNo("PD202611170001");
        c.setWarehouseId(3L);
        c.setPurpose(purpose);
        c.setScope(CountScope.PICKED);
        c.setStatus(status);
        c.setVersion(0);
        c.setCountDate(LocalDate.of(2026, 11, 17));
        c.setBookTime(java.time.OffsetDateTime.parse("2026-11-17T10:00:00+08:00"));
        c.setCreateBy(1L);
        c.setCounterId(1L);
        return c;
    }

    private static InvCountItem item(int seq, String book, String counted) {
        InvCountItem i = new InvCountItem();
        i.setId(100L + seq);
        i.setSeq(seq);
        i.setMaterialSkuId(10L + seq);
        i.setBookQty(new BigDecimal(book));
        i.setCountedQty(counted == null ? null : new BigDecimal(counted));
        return i;
    }
}
