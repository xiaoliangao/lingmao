package com.lingmao.scm.module.style.service.impl;

import com.lingmao.scm.common.excel.ImportSource;
import com.lingmao.scm.IntegrationTest;
import com.lingmao.scm.TestIdentity;
import com.lingmao.scm.TestStyleColors;
import com.lingmao.scm.common.excel.Excel;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.exception.GlobalExceptionHandler;
import com.lingmao.scm.common.file.FileUrlSigner;
import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.dto.FieldChangeVO;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.DocLogService;
import com.lingmao.scm.module.style.dto.SkuPriceBatch;
import com.lingmao.scm.module.style.dto.SkuPrices;
import com.lingmao.scm.module.style.dto.SkuSelection;
import com.lingmao.scm.module.style.dto.StyleCreateReq;
import com.lingmao.scm.module.style.dto.StyleColorInput;
import com.lingmao.scm.module.style.dto.StyleCreateResult;
import com.lingmao.scm.module.style.dto.StyleListVO;
import com.lingmao.scm.module.style.dto.StylePickQuery;
import com.lingmao.scm.module.style.dto.StylePickVO;
import com.lingmao.scm.module.style.dto.StyleQuery;
import com.lingmao.scm.module.style.dto.StyleSkuSaveReq;
import com.lingmao.scm.module.style.dto.StyleSkuVO;
import com.lingmao.scm.module.style.entity.StyleStatus;
import com.lingmao.scm.module.style.service.StyleService;
import com.lingmao.scm.module.system.cache.DictCache;
import com.lingmao.scm.module.system.dto.DictDataSaveReq;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.module.system.service.UserService;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * 款式在真库上（RFC 005 §10、§12）：同一设计师并发建款号不重复、设计师编号锁上；花名能搜；
 * 一键生成 ON CONFLICT 只补缺；颜色、条码的唯一索引；被价格档案引用时删除被外键拦住（1005）、什么都没删；
 * 导入建品牌、生成 SKU；列表、选款式的 SQL。每个测试自己造品类、尺码组、颜色、设计师、品牌，名字随机
 */
@IntegrationTest
class StyleServiceImplIT {

    private static final List<String> SIZES = List.of("S", "M", "L", "XL", "XXL");

    @org.junit.jupiter.api.BeforeEach
    void loginFixture() {
        var permissions = List.of("style:style:import", "style:style:add", "style:style:edit", "techpack:cost:query");
        TestIdentity.grant(jdbcTemplate, 900502L, permissions);
        TestIdentity.login(900502L, permissions);
    }

    @org.junit.jupiter.api.AfterEach
    void clearIdentity() { TestIdentity.clear(); }

    @Autowired
    private StyleService styleService;
    @Autowired
    private DocLogService docLogService;
    @Autowired
    private UserService userService;
    @Autowired
    private DictDataService dictDataService;
    @Autowired
    private GlobalExceptionHandler handler;
    @Autowired
    private FileUrlSigner signer;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private DictCache dictCache;

    /** 品牌是迁移要求为空的共享字典；只清理本例创建的行，不能让类执行顺序影响预置数据检查。 */
    private final List<Long> fixtureBrandIds = new ArrayList<>();

    @AfterEach
    void removeFixtureBrands() {
        try {
            for (Long id : fixtureBrandIds) {
                // Service.delete 是逻辑删除；夹具应物理清理，SchemaConventionsIT 要核对所有品牌行均未预置。
                jdbcTemplate.update("DELETE FROM sys_dict_data WHERE id = ? AND type_code = 'brand'", id);
            }
        } finally {
            if (!fixtureBrandIds.isEmpty()) dictCache.evictAfterCommit("brand");
        }
    }

    /**
     * 规则（RFC 005 §10）：同一设计师同一天两个人同时建款，sys_serial 这一行的锁让他们排队，款号不重复、连着号；
     * 设计师编号第一次用来编号后锁上，再用一个对不上的编号去锁 → 1002
     */
    @Test
    void create_concurrentSameDesigner_codesDistinct() throws Exception {
        Fixture f = fixture();
        CountDownLatch start = new CountDownLatch(1);
        // 线程池里的线程没有登录信息：带上主线程的（品类线要从权限里读，RFC 013 §2）
        SecurityContext login = SecurityContextHolder.getContext();
        Callable<StyleCreateResult> task = () -> {
            SecurityContextHolder.setContext(login);
            try {
                start.await();
                return styleService.create(req(f, "并发测试款"));
            } finally {
                SecurityContextHolder.clearContext();
            }
        };
        List<StyleCreateResult> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<StyleCreateResult> a = pool.submit(task);
            Future<StyleCreateResult> b = pool.submit(task);
            start.countDown();
            results.add(a.get());
            results.add(b.get());
        }

        String prefix = "FS" + LocalDate.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ofPattern("yyMMdd")) + f.designerNo();
        assertThat(results).extracting(StyleCreateResult::code).doesNotHaveDuplicates()
                .allSatisfy(code -> assertThat(code).startsWith(prefix).hasSize(prefix.length() + 2));
        assertThat(jdbcTemplate.queryForObject("SELECT designer_no_locked FROM sys_user WHERE id = ?", Boolean.class, f.designerId()))
                .isTrue();
        BizException e = catchThrowableOfType(BizException.class, () -> userService.lockDesignerNo(f.designerId(), "00"));
        assertThat(e.getCode()).isEqualTo(ErrorCodes.STATE_CHANGED);
    }

    /** 规则（PRD §6.2 验收 7 前半）：花名能搜；关键字有空格时按几个款号查；品类按上级筛连同下级 */
    @Test
    void page_aliasCodesAndCategory() {
        Fixture f = fixture();
        StyleCreateReq first = req(f, "列表测试款");
        first.setAliasName("小风衣");
        StyleCreateResult a = styleService.create(first);
        StyleCreateResult b = styleService.create(req(f, "列表测试款二"));

        StyleQuery byAlias = new StyleQuery();
        byAlias.setKeyword("小风衣");
        assertThat(styleService.page(byAlias).getList()).extracting(StyleListVO::getCode).contains(a.code());

        StyleQuery byCodes = new StyleQuery();
        byCodes.setKeyword(a.code().toLowerCase() + " " + b.code());
        assertThat(styleService.page(byCodes).getList()).extracting(StyleListVO::getCode)
                .containsExactlyInAnyOrder(a.code(), b.code());

        StyleQuery byParent = new StyleQuery();
        byParent.setCategoryId(f.parentCategoryId());
        List<StyleListVO> rows = styleService.page(byParent).getList();
        assertThat(rows).extracting(StyleListVO::getCode).containsExactlyInAnyOrder(a.code(), b.code());
        assertThat(rows).allSatisfy(r -> {
            assertThat(r.getCategoryName()).isEqualTo(f.leafName());
            assertThat(r.getSizeCount()).isEqualTo(5);
            assertThat(r.getColorCount()).isEqualTo(1);
            assertThat(r.getSkuCount()).isEqualTo(5);
            assertThat(r.getDesignerName()).isEqualTo(f.designerName());
        });
    }

    /**
     * 规则（RFC 005 §5）：建款带一色生成 5 个；再点生成 0 个（ON CONFLICT 只补缺）；加第二色再生成补 5 个；
     * 同一个颜色再加一次 → 1000；生成过 SKU 的颜色不能去掉。启用后选款式能选到它，草稿时选不到；选款式按品牌名称能搜到
     */
    @Test
    void colorsAndGenerate_idempotent() {
        Fixture f = fixture();
        StyleCreateResult r = styleService.create(req(f, "生成测试款"));
        assertThat(r.skuCount()).isEqualTo(5);
        assertThat(styleService.generateSkus(r.id(), null)).isZero();

        long second = color();
        styleService.addColors(r.id(), TestStyleColors.colors(second));
        assertThat(styleService.generateSkus(r.id(), null)).isEqualTo(5);
        assertThat(styleService.skus(r.id())).hasSize(10)
                .first().extracting(StyleSkuVO::code).isEqualTo(r.code() + "-" + f.colorCode() + "-S");

        assertThat(catchThrowableOfType(BizException.class, () -> styleService.addColors(r.id(), TestStyleColors.colors(second))))
                .hasMessageStartingWith("已经有这个颜色了");
        assertThat(catchThrowableOfType(BizException.class, () -> styleService.removeColor(r.id(), second)))
                .hasMessageStartingWith("这个颜色已经生成了 SKU，只能停用");
        // 两个人同时加同一个颜色：唯一索引兜底
        assertThat(catchThrowableOfType(DuplicateKeyException.class, () -> jdbcTemplate.update(
                "INSERT INTO sty_style_color (style_id, color_id, seq) VALUES (?, ?, 9)", r.id(), second))).isNotNull();

        StylePickQuery pick = new StylePickQuery();
        pick.setKeyword(r.code());
        assertThat(styleService.pick(pick).getList()).isEmpty();
        styleService.enable(r.id());
        pick.setCategoryId(f.parentCategoryId());
        List<StylePickVO> picked = styleService.pick(pick).getList();
        assertThat(picked).singleElement().satisfies(p -> {
            assertThat(p.getId()).isEqualTo(r.id());
            assertThat(p.getColors()).hasSize(2);
        });
        // 品牌按名称搜（不分大小写），字典的 value 不算
        StylePickQuery byBrand = new StylePickQuery();
        byBrand.setKeyword(f.brandLabel().toUpperCase());
        assertThat(styleService.pick(byBrand).getList()).extracting(StylePickVO::getId).containsExactly(r.id());
        byBrand.setKeyword(f.brand());
        assertThat(styleService.pick(byBrand).getList()).isEmpty();
        // 几个款号一起查
        StylePickQuery byCodes = new StylePickQuery();
        byCodes.setKeyword(r.code().toLowerCase() + "，NO-SUCH-STYLE");
        assertThat(styleService.pick(byCodes).getList()).extracting(StylePickVO::getId).containsExactly(r.id());
    }

    /** 规则：条码有值时全表唯一（部分唯一索引），Service 先查给出是哪个 SKU；空的不算重复 */
    @Test
    void barcode_uniqueWhenSet() {
        Fixture f = fixture();
        StyleCreateResult r = styleService.create(req(f, "条码测试款"));
        List<StyleSkuVO> skus = styleService.skus(r.id());
        String barcode = "69" + ThreadLocalRandom.current().nextLong(1_000_000_000_000L);
        styleService.updateSku(r.id(), skus.get(0).id(), skuReq(barcode));
        styleService.updateSku(r.id(), skus.get(1).id(), skuReq(null));
        styleService.updateSku(r.id(), skus.get(2).id(), skuReq(null));

        assertThat(catchThrowableOfType(BizException.class, () -> styleService.updateSku(r.id(), skus.get(1).id(), skuReq(barcode))))
                .hasMessage("条码 " + barcode + " 已经给了 SKU " + skus.get(0).code());
        assertThat(catchThrowableOfType(DuplicateKeyException.class, () -> jdbcTemplate.update(
                "UPDATE sty_style_sku SET barcode = ? WHERE id = ?", barcode, skus.get(1).id()))).isNotNull();
    }

    /**
     * 规则（RFC 005 §4、§10）：款式被价格档案引用了，删除整个回滚：1005"已被价格档案引用"，SKU、颜色、图、操作记录都还在；
     * 去掉引用以后能删干净
     */
    @Test
    void delete_referencedByPrice_1005AndNothingDeleted() {
        Fixture f = fixture();
        StyleCreateResult r = styleService.create(req(f, "外键测试款"));
        styleService.replaceImages(r.id(), List.of(image("s")));
        long supplierId = supplier();
        jdbcTemplate.update("""
                INSERT INTO prc_price (type, supplier_id, style_id, process_mode, price, unit, tax_pct, effective_date)
                VALUES ('PROCESS', ?, ?, 'CMT', 35, 'PIECE', 0, CURRENT_DATE)""", supplierId, r.id());

        DataIntegrityViolationException e = catchThrowableOfType(DataIntegrityViolationException.class,
                () -> styleService.delete(r.id()));

        R<Void> result = handler.handleDataIntegrity(e, new MockHttpServletRequest("DELETE", "/api/styles/" + r.id()));
        assertThat(result.getCode()).isEqualTo(ErrorCodes.HAS_DOWNSTREAM);
        assertThat(result.getMsg()).isEqualTo("已被价格档案引用，不能删除，只能停用");
        assertThat(count("SELECT count(*) FROM sty_style_sku WHERE style_id = ?", r.id())).isEqualTo(5);
        assertThat(count("SELECT count(*) FROM sty_style_color WHERE style_id = ?", r.id())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM biz_attachment WHERE doc_type = 'STYLE' AND doc_id = ?", r.id())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM biz_doc_log WHERE doc_type = 'STYLE' AND doc_id = ?", r.id())).isPositive();

        jdbcTemplate.update("DELETE FROM prc_price WHERE style_id = ?", r.id());
        styleService.delete(r.id());
        assertThat(count("SELECT count(*) FROM sty_style WHERE id = ?", r.id())).isZero();
        assertThat(count("SELECT count(*) FROM biz_attachment WHERE doc_type = 'STYLE' AND doc_id = ?", r.id())).isZero();
    }

    /**
     * 规则（RFC 005 §8）：导入在真库上：品牌字典里没有的新建、默认加工厂按简称对上、颜色 × 尺码生成 SKU、状态启用；
     * 导出两张表，款式表能原样认回来（款号已存在的报错，导入只新增）。导入的款没有设计师，顺带测取名字不出空指针
     */
    @Test
    void importAndExport_realDatabase() throws IOException {
        Fixture f = fixture();
        long supplierId = supplier();
        String shortName = jdbcTemplate.queryForObject("SELECT short_name FROM sup_supplier WHERE id = ?", String.class, supplierId);
        String code = "IT" + ThreadLocalRandom.current().nextLong(1_000_000_000L);
        String brand = "IT新品牌" + ThreadLocalRandom.current().nextLong(1_000_000L);
        byte[] bytes = workbook(new Object[][]{
                {"款号", "款式名称", "大类", "品牌", "品类", "年份", "季节", "尺码组", "颜色", "默认加工厂", "版型库单号", "吊牌价", "参考成本价"},
                {code, "导入测试款", "非通勤裤", brand, f.leafPath(), "2027", "春季", f.sizeGroupName(), f.colorCode(), shortName, "BX-01", "199", "80"}});

        var imported = styleService.importExcel(ImportSource.file(new MockMultipartFile("file", "款式.xlsx", Excel.CONTENT_TYPE, bytes)));
        fixtureBrandIds.add(jdbcTemplate.queryForObject(
                "SELECT id FROM sys_dict_data WHERE type_code = 'brand' AND label = ? AND deleted = false", Long.class, brand));
        assertThat(imported.total()).isEqualTo(1);

        long id = jdbcTemplate.queryForObject("SELECT id FROM sty_style WHERE code = ?", Long.class, code);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM sty_style WHERE id = ?", String.class, id))
                .isEqualTo(StyleStatus.ENABLED.name());
        assertThat(jdbcTemplate.queryForObject("SELECT default_factory_id FROM sty_style WHERE id = ?", Long.class, id))
                .isEqualTo(supplierId);
        assertThat(jdbcTemplate.queryForObject("SELECT legacy_attrs ->> '版型库单号' FROM sty_style WHERE id = ?", String.class, id))
                .isEqualTo("BX-01");
        assertThat(count("SELECT count(*) FROM sty_style_sku WHERE style_id = ?", id)).isEqualTo(5);
        assertThat(count("SELECT count(*) FROM sys_dict_data WHERE type_code = 'brand' AND label = ? AND deleted = false", brand))
                .isEqualTo(1);

        assertThat(styleService.skus(id)).allSatisfy(k -> {
            assertThat(k.tagPrice()).isEqualByComparingTo("199");
            assertThat(k.costPrice()).isNull();
        });
        assertThat(styleService.detail(id).getMissingColorImages()).isOne();

        // 没有设计师、版师、建档人的款：列表、详情、导出取名字不出空指针
        StyleQuery query = new StyleQuery();
        query.setIds(List.of(id));
        assertThat(styleService.page(query).getList()).singleElement()
                .satisfies(r -> assertThat(r.getDesignerName()).isNull());
        assertThat(styleService.detail(id).getDefaultFactoryName()).isEqualTo(shortName);
        byte[] exported = styleService.export(query);
        try (XSSFWorkbook book = new XSSFWorkbook(new ByteArrayInputStream(exported))) {
            assertThat(book.getSheet("款式").getRow(1).getCell(0).getStringCellValue()).isEqualTo(code);
            assertThat(book.getSheet("导出 SKU").getPhysicalNumberOfRows()).isEqualTo(6);
        }
        BizException again = catchThrowableOfType(BizException.class, () -> styleService.importExcel(
                ImportSource.file(new MockMultipartFile("file", "款式.xlsx", Excel.CONTENT_TYPE, exported))));
        assertThat(again.getCode()).isEqualTo(ErrorCodes.IMPORT_INVALID);
    }

    /** 复制成新款、样衣转款带着"其他图片"建（RFC 023 §12、PRD §6.3）；主图还是颜色的图。12-04 联调发现字段被去掉、新建全报 400 */
    @Test
    void create_keepsOtherImages() {
        Fixture f = fixture();
        StyleCreateReq form = req(f, "带其他图片");
        form.setImages(List.of(image("背面")));
        long id = styleService.create(form).id();
        assertThat(styleService.detail(id).getImages()).singleElement().satisfies(a -> assertThat(a.url()).contains("背面"));
        assertThat(styleService.detail(id).getImage().url()).contains("color-" + f.colorId());
    }

    /** RFC 028 #1：新建、复制、样衣转款共用 create，可先不带颜色图；启用仍拦，补图后主图正确。 */
    @Test
    void createWithoutColorImage_canSaveButNeedsImageToEnable() {
        Fixture f = fixture();
        StyleCreateReq form = req(f, "无图草稿");
        form.setColors(List.of(new StyleColorInput(f.colorId(), null)));
        long id = styleService.create(form).id();
        assertThat(styleService.detail(id).getMissingColorImages()).isOne();
        assertThat(styleService.detail(id).getImage()).isNull();
        assertThat(catchThrowableOfType(BizException.class, () -> styleService.enable(id)).getMessage()).contains("还没有图");
        styleService.replaceColorImage(id, f.colorId(), image("补齐颜色"));
        styleService.enable(id);
        assertThat(styleService.detail(id).getStatus()).isEqualTo(StyleStatus.ENABLED);
        assertThat(styleService.detail(id).getImage().url()).contains("补齐颜色");
    }

    @Test
    void selectedSkusAndMainImageFollowColorOrder() {
        Fixture f = fixture();
        long id = styleService.create(req(f, "款色图")).id();
        long first = f.colorId(), second = color();
        styleService.replaceImages(id, List.of(image("旧图")));
        styleService.addColors(id, TestStyleColors.colors(second));
        assertThat(styleService.generateSkus(id, new SkuSelection(List.of(second), List.of("M", "XL")))).isEqualTo(2);
        assertThat(styleService.generateSkus(id, new SkuSelection(List.of(second), List.of("M")))).isZero();
        assertThat(styleService.skus(id)).filteredOn(k -> k.colorId() == second)
                .extracting(StyleSkuVO::sizeCode).containsExactly("M", "XL");
        styleService.replaceColorImage(id, second, image("第二色"));
        assertThat(styleService.detail(id).getImage().url()).contains("color-" + first);
        styleService.reorderColors(id, List.of(second, first));
        assertThat(styleService.mainImages(List.of(id)).get(id).url()).contains("第二色");
        styleService.disableColor(id, second);
        assertThat(styleService.orderInfos(List.of(id)).get(id).image().url()).contains("color-" + first);
        jdbcTemplate.update("DELETE FROM biz_attachment WHERE doc_type = 'STYLE_COLOR' AND doc_id IN (SELECT id FROM sty_style_color WHERE style_id = ?)", id);
        assertThat(styleService.detail(id).getImage().url()).contains("旧图");
        assertThat(styleService.detail(id).getMissingColorImages()).isOne();
        assertThat(catchThrowableOfType(BizException.class, () -> styleService.enable(id))).satisfies(e -> {
            assertThat(e.getCode()).isEqualTo(1000);
            assertThat(e.getMessage()).contains(f.colorCode(), "还没有图");
        });
    }

    @Test
    void skuPricePatchRangesAuditAndProtectedReplacement() throws Exception {
        Fixture f = fixture();
        StyleCreateReq form = req(f, "SKU 七种价格");
        SkuPrices defaults = new SkuPrices();
        defaults.setTagPrice(new BigDecimal("199"));
        defaults.setCostPrice(new BigDecimal("17"));
        defaults.setGuidePrice(new BigDecimal("219"));
        defaults.setAgentPrice(new BigDecimal("100"));
        form.setPrices(defaults);
        long id = styleService.create(form).id();
        var skus = styleService.skus(id);
        long skuId = skus.getFirst().id();
        var selection = List.of(skuId, skus.get(1).id());
        var patch = new java.util.HashMap<String, BigDecimal>();
        patch.put("tagPrice", new BigDecimal("219"));
        patch.put("guidePrice", null);
        assertThat(styleService.updatePrices(id, new SkuPriceBatch(selection, patch))).isEqualTo(2);
        assertThat(styleService.updatePrices(id, new SkuPriceBatch(selection, patch))).isZero();
        var own = styleService.skus(id).getFirst();
        assertThat(own.costPrice()).isEqualByComparingTo("17");
        assertThat(own.agentPrice()).isEqualByComparingTo("100");
        assertThat(own.guidePrice()).isNull();
        assertThat(styleService.detail(id).getTagPrice()).isEqualByComparingTo("199");
        assertThat(styleService.detail(id).getTagPriceMax()).isEqualByComparingTo("219");
        StyleQuery q = new StyleQuery();
        q.setIds(List.of(id));
        assertThat(styleService.page(q).getList().getFirst().getTagPriceMax()).isEqualByComparingTo("219");
        assertThat(styleService.orderInfos(List.of(id)).get(id).skus()).filteredOn(k -> k.id() == skuId)
                .singleElement().satisfies(k -> assertThat(k.tagPrice()).isEqualByComparingTo("219"));
        assertThat(count("SELECT count(*) FROM sys_data_log WHERE table_name = 'sty_style_sku' AND row_id = ? AND action = 'UPDATE'", skuId)).isOne();
        long other = styleService.create(req(f, "别款")).id();
        long foreignSku = styleService.skus(other).getFirst().id();
        assertThat(catchThrowableOfType(BizException.class, () -> styleService.updatePrices(id, new SkuPriceBatch(List.of(skuId, foreignSku), patch))).getCode()).isEqualTo(400);
        assertThat(catchThrowableOfType(BizException.class, () -> styleService.updatePrices(id, new SkuPriceBatch(selection, Map.of("other", BigDecimal.ONE)))).getCode()).isEqualTo(400);

        try (var book = new XSSFWorkbook(new ByteArrayInputStream(styleService.export(q)))) {
            var sheet = book.getSheet("款式");
            int priceColumn = java.util.stream.StreamSupport.stream(sheet.getRow(0).spliterator(), false)
                    .filter(c -> c.getStringCellValue().equals("吊牌价")).findFirst().orElseThrow().getColumnIndex();
            assertThat(sheet.getRow(1).getCell(priceColumn).getStringCellValue()).isEqualTo("199–219");
        }
        for (var k : skus.subList(2, skus.size())) styleService.disableSku(id, k.id());
        assertThat(styleService.detail(id).getTagPrice()).isEqualByComparingTo("219");
        styleService.enableSku(id, skus.get(2).id());
        assertThat(styleService.detail(id).getTagPrice()).isEqualByComparingTo("199");
        TestIdentity.login(900502L, List.of("style:style:edit", "style:style:export"));
        assertThat(styleService.skus(id).getFirst().costPrice()).isNull();
        assertThat(styleService.updatePrices(id, new SkuPriceBatch(selection, Map.of("costPrice", BigDecimal.ONE)))).isZero();
        StyleSkuSaveReq update = skuReq("NEW" + skuId);
        update.setBaseSalePrice(new BigDecimal("80"));
        styleService.updateSku(id, skuId, update);   // 未给成本价，保留原值
        update.setCostPrice(BigDecimal.ONE);
        styleService.updateSku(id, skuId, update);   // 给了也保留
        own = styleService.skus(id).getFirst();
        assertThat(own.tagPrice()).isNull();
        assertThat(own.agentPrice()).isNull();
        assertThat(own.baseSalePrice()).isEqualByComparingTo("80");
        assertThat(jdbcTemplate.queryForObject("SELECT cost_price FROM sty_style_sku WHERE id = ?", BigDecimal.class, skuId)).isEqualByComparingTo("17");
        try (XSSFWorkbook book = new XSSFWorkbook(new ByteArrayInputStream(styleService.exportPrices(q)))) {
            assertThat(book.getSheetAt(0).getPhysicalNumberOfRows()).isEqualTo(6);
            var header = book.getSheetAt(0).getRow(0);
            assertThat(java.util.stream.StreamSupport.stream(header.spliterator(), false).map(c -> c.getStringCellValue()).toList()).contains("基础售价", "指导价").doesNotContain("成本价");
        }
    }

    // ---------- 造数据 ----------

    /** 规则（RFC 013 §2）：大类定品类线；只看鞋类的人列表里没有服装的款、详情 404，也建不了服装大类的款 */
    @Test
    void productLine_footwearUserCannotSeeApparel() {
        Fixture f = fixture();
        StyleCreateResult apparel = styleService.create(req(f, "品类线服装款"));   // FS 非通勤裤 → 服装
        StyleCreateReq shoe = req(f, "品类线鞋款");
        shoe.setStyleClass("XZ");
        StyleCreateResult footwear = styleService.create(shoe);
        assertThat(styleService.detail(apparel.id()).getProductLine()).isEqualTo("APPAREL");
        assertThat(styleService.detail(footwear.id()).getProductLine()).isEqualTo("FOOTWEAR");

        TestIdentity.login(900502L, List.of("style:style:add", "line:FOOTWEAR"));
        StyleQuery query = new StyleQuery();
        query.setCategoryId(f.parentCategoryId());
        assertThat(styleService.page(query).getList()).extracting(StyleListVO::getId).containsExactly(footwear.id());
        assertThat(catchThrowableOfType(BizException.class, () -> styleService.detail(apparel.id())).getCode()).isEqualTo(404);
        BizException e = catchThrowableOfType(BizException.class, () -> styleService.create(req(f, "鞋类的人建服装款")));
        assertThat(e.getMessage()).contains("看不到的品类线");
    }

    /** 规则（RFC 016 §3）：改款式在操作记录里留改了哪些字段，字典值记中文；参考成本价没有"看成本"的人只看到"改了" */
    @Test
    void update_recordsFieldDiff() {
        Fixture f = fixture();
        StyleCreateReq req = req(f, "改动记录款");
        long id = styleService.create(req).id();
        req.setName("改动记录款二");
        req.setSeason("SUMMER");
        jdbcTemplate.update("UPDATE sty_style SET ref_cost = 88.50, product_name = ? WHERE id = ?", "旧品名", id);

        styleService.update(id, req);

        List<FieldChangeVO> diff = docLogService.list(BizType.STYLE, id).stream().filter(l -> "update".equals(l.action()))
                .findFirst().orElseThrow().diff();
        assertThat(diff).extracting(FieldChangeVO::field).containsExactly("name", "season");
        Map<String, String> seasons = dictDataService.labels("season");
        assertThat(diff.get(1)).extracting(FieldChangeVO::before, FieldChangeVO::after)
                .containsExactly(seasons.get("SPRING"), seasons.get("SUMMER"));
        assertThat(jdbcTemplate.queryForObject("SELECT product_name FROM sty_style WHERE id = ?", String.class, id)).isEqualTo("旧品名");
        assertThat(jdbcTemplate.queryForObject("SELECT ref_cost FROM sty_style WHERE id = ?", BigDecimal.class, id)).isEqualByComparingTo("88.50");
    }

    /**
     * 规则（RFC 033 §3.1，docs/api/01 §3.17.6）：一步换尺码组——删掉全部 SKU、按启用的颜色 × 新尺码组重新生成；
     * 每个颜色原来几个 SKU 哪一项价格都一样的照带，不一样的空着；吊牌价刷新；操作记录写换了什么。
     * 和现在一样、停用的尺码组 1000；有一个 SKU 被引用（成品库存）删不掉：1000 说是哪个码哪个颜色，整个回滚
     */
    @Test
    void switchSizeGroup_carriesUniformPrices_rollsBackWhenReferenced() {
        Fixture f = fixture();
        StyleCreateResult r = styleService.create(req(f, "换尺码组测试款"));
        long second = color();
        styleService.addColors(r.id(), TestStyleColors.colors(second));
        styleService.generateSkus(r.id(), null);
        assertThat(count("SELECT count(*) FROM sty_style_sku WHERE style_id = ?", r.id())).isEqualTo(10);
        // 第一个颜色：吊牌价都是 199、成本价有一个不一样；第二个颜色：吊牌价不一样、零售价都是 299
        jdbcTemplate.update("UPDATE sty_style_sku SET tag_price = 199, cost_price = CASE WHEN size_code = 'S' THEN 51 ELSE 50 END "
                + "WHERE style_id = ? AND color_id = ?", r.id(), f.colorId());
        jdbcTemplate.update("UPDATE sty_style_sku SET tag_price = CASE WHEN size_code = 'XXL' THEN 219 ELSE 209 END, list_price = 299 "
                + "WHERE style_id = ? AND color_id = ?", r.id(), second);
        String suffix = Long.toString(ThreadLocalRandom.current().nextLong(1_000_000_000L), 36);
        long target = jdbcTemplate.queryForObject("INSERT INTO bas_size_group (name, base_size) VALUES (?, 'L') RETURNING id",
                Long.class, "IT换码" + suffix);
        jdbcTemplate.update("INSERT INTO bas_size_group_item (size_group_id, seq, size_code) VALUES (?, 1, 'M'), (?, 2, 'L'), (?, 3, 'XL')",
                target, target, target);
        long off = jdbcTemplate.queryForObject("INSERT INTO bas_size_group (name, base_size, status) VALUES (?, 'M', 0) RETURNING id",
                Long.class, "IT停用码" + suffix);
        jdbcTemplate.update("INSERT INTO bas_size_group_item (size_group_id, seq, size_code) VALUES (?, 1, 'M'), (?, 2, 'L'), (?, 3, 'XL')",
                off, off, off);

        assertThat(catchThrowableOfType(BizException.class, () -> styleService.switchSizeGroup(r.id(), f.sizeGroupId())))
                .satisfies(e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.BIZ_ERROR)).hasMessageContaining("不用换");
        assertThat(catchThrowableOfType(BizException.class, () -> styleService.switchSizeGroup(r.id(), off)))
                .hasMessage("尺码组「IT停用码" + suffix + "」已经停用了，请换一个");

        // 被成品库存引用的 SKU：删不掉，整个回滚（一个 SKU 都没少、尺码组没换）
        long warehouse = jdbcTemplate.queryForObject("INSERT INTO bas_warehouse (code, name, type) VALUES (?, ?, 'FINISHED') RETURNING id",
                Long.class, "ITSW" + suffix, "IT换码成品仓" + suffix);
        long referenced = jdbcTemplate.queryForObject("SELECT id FROM sty_style_sku WHERE style_id = ? AND color_id = ? AND size_code = 'L'",
                Long.class, r.id(), second);
        jdbcTemplate.update("INSERT INTO fg_stock (warehouse_id, style_sku_id, qty) VALUES (?, ?, 3)", warehouse, referenced);
        String secondName = jdbcTemplate.queryForObject("SELECT name FROM bas_color WHERE id = ?", String.class, second);
        assertThat(catchThrowableOfType(BizException.class, () -> styleService.switchSizeGroup(r.id(), target)))
                .satisfies(e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.BIZ_ERROR))
                .hasMessage("L " + secondName + " 已经下过单，不能换尺码组");
        assertThat(count("SELECT count(*) FROM sty_style_sku WHERE style_id = ?", r.id())).isEqualTo(10);
        assertThat(jdbcTemplate.queryForObject("SELECT size_group_id FROM sty_style WHERE id = ?", Long.class, r.id())).isEqualTo(f.sizeGroupId());

        jdbcTemplate.update("DELETE FROM fg_stock WHERE style_sku_id = ?", referenced);
        jdbcTemplate.update("DELETE FROM bas_warehouse WHERE id = ?", warehouse);
        assertThat(styleService.switchSizeGroup(r.id(), target)).isEqualTo(6);

        assertThat(jdbcTemplate.queryForObject("SELECT size_group_id FROM sty_style WHERE id = ?", Long.class, r.id())).isEqualTo(target);
        List<Map<String, Object>> skus = jdbcTemplate.queryForList("""
                SELECT color_id, size_code, code, tag_price, cost_price, list_price FROM sty_style_sku WHERE style_id = ?
                ORDER BY color_id = ? DESC, size_code""", r.id(), f.colorId());
        assertThat(skus).extracting(m -> m.get("size_code")).containsExactly("L", "M", "XL", "L", "M", "XL");
        assertThat(skus).extracting(m -> m.get("code")).contains(r.code() + "-" + f.colorCode() + "-M");
        assertThat(skus.subList(0, 3)).allSatisfy(m -> {
            assertThat((BigDecimal) m.get("tag_price")).isEqualByComparingTo("199");
            assertThat(m.get("cost_price")).isNull();
            assertThat(m.get("list_price")).isNull();
        });
        assertThat(skus.subList(3, 6)).allSatisfy(m -> {
            assertThat(m.get("tag_price")).isNull();
            assertThat((BigDecimal) m.get("list_price")).isEqualByComparingTo("299");
        });
        assertThat(jdbcTemplate.queryForObject("SELECT tag_price FROM sty_style WHERE id = ?", BigDecimal.class, r.id()))
                .isEqualByComparingTo("199");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT remark FROM biz_doc_log WHERE doc_type = 'STYLE' AND doc_id = ? ORDER BY id DESC LIMIT 1", String.class, r.id()))
                .isEqualTo("换尺码组 " + f.sizeGroupName() + " → IT换码" + suffix + "，重新生成 6 个 SKU");
    }

    private record Fixture(long parentCategoryId, long leafId, String leafName, String leafPath, long sizeGroupId,
                           String sizeGroupName, long designerId, String designerName, String designerNo, String brand,
                           String brandLabel, long colorId, String colorCode) {
    }

    /** 一个新的两级品类、一个 S–XXL 的尺码组、一个颜色、一个有编号的设计师、一个品牌 */
    private Fixture fixture() {
        String suffix = Long.toString(ThreadLocalRandom.current().nextLong(1_000_000_000L), 36);
        String parentName = "IT女装" + suffix;
        String leafName = "IT风衣" + suffix;
        long parentId = jdbcTemplate.queryForObject(
                "INSERT INTO bas_category (parent_id, name, level) VALUES (NULL, ?, 1) RETURNING id", Long.class, parentName);
        long leafId = jdbcTemplate.queryForObject(
                "INSERT INTO bas_category (parent_id, name, level) VALUES (?, ?, 2) RETURNING id", Long.class, parentId, leafName);
        String groupName = "IT字母码" + suffix;
        long groupId = jdbcTemplate.queryForObject(
                "INSERT INTO bas_size_group (name, base_size) VALUES (?, 'M') RETURNING id", Long.class, groupName);
        for (int i = 0; i < SIZES.size(); i++) {
            jdbcTemplate.update("INSERT INTO bas_size_group_item (size_group_id, seq, size_code) VALUES (?, ?, ?)",
                    groupId, i + 1, SIZES.get(i));
        }
        long colorId = color();
        String colorCode = jdbcTemplate.queryForObject("SELECT code FROM bas_color WHERE id = ?", String.class, colorId);
        String designerNo = freeDesignerNo();
        String designerName = "IT设计师" + suffix;
        long designerId = jdbcTemplate.queryForObject(
                "INSERT INTO sys_user (username, password, nickname, designer_no) VALUES (?, 'x', ?, ?) RETURNING id",
                Long.class, "it_designer_" + suffix, designerName, designerNo);
        DictDataSaveReq brand = new DictDataSaveReq();
        brand.setTypeCode("brand");
        brand.setLabel("IT品牌" + suffix);
        brand.setValue("ITB" + suffix.toUpperCase());
        fixtureBrandIds.add(dictDataService.create(brand));
        return new Fixture(parentId, leafId, leafName, parentName + "/" + leafName, groupId, groupName, designerId, designerName,
                designerNo, brand.getValue(), brand.getLabel(), colorId, colorCode);
    }

    private StyleCreateReq req(Fixture f, String name) {
        StyleCreateReq req = new StyleCreateReq();
        req.setCodeMode(StyleCreateReq.CodeMode.AUTO);
        req.setName(name);
        req.setStyleClass("FS");
        req.setBrand(f.brand());
        req.setCategoryId(f.leafId());
        req.setYear(2027);
        req.setSeason("SPRING");
        req.setSizeGroupId(f.sizeGroupId());
        req.setDesignerId(f.designerId());
        req.setColors(TestStyleColors.colors(f.colorId()));
        return req;
    }

    private long color() {
        String code;
        do {
            code = Long.toString(ThreadLocalRandom.current().nextLong(36L * 36 * 36), 36).toUpperCase();
        } while (code.length() < 2 || count("SELECT count(*) FROM bas_color WHERE code = ?", code) > 0);
        return jdbcTemplate.queryForObject("INSERT INTO bas_color (code, name) VALUES (?, ?) RETURNING id", Long.class,
                code, "IT色" + code + ThreadLocalRandom.current().nextInt(1_000_000));
    }

    /** 01–99 里没人用的编号（删了的人的也算用过） */
    private String freeDesignerNo() {
        for (int i = 0; i < 200; i++) {
            String no = String.format("%02d", ThreadLocalRandom.current().nextInt(1, 100));
            if (count("SELECT count(*) FROM sys_user WHERE designer_no = ?", no) == 0) {
                return no;
            }
        }
        throw new IllegalStateException("01-99 的设计师编号都被占了：清一下 IT 库");
    }

    private long supplier() {
        String code = "ITS" + ThreadLocalRandom.current().nextLong(1_000_000_000L);
        return jdbcTemplate.queryForObject("INSERT INTO sup_supplier (code, name, short_name) VALUES (?, ?, ?) RETURNING id",
                Long.class, code, "IT加工厂全称" + code, "IT加工厂" + code);
    }

    private static StyleSkuSaveReq skuReq(String barcode) {
        StyleSkuSaveReq req = new StyleSkuSaveReq();
        req.setBarcode(barcode);
        return req;
    }

    private AttachmentReq image(String name) {
        AttachmentReq req = new AttachmentReq();
        req.setUrl(signer.sign("/files/2026/11/15/" + name + ".jpg"));
        req.setName(name + ".jpg");
        req.setSize(1024L);
        return req;
    }

    private int count(String sql, Object... args) {
        return jdbcTemplate.queryForObject(sql, Integer.class, args);
    }

    /** 一张"数据"表，全是文字格子 */
    private static byte[] workbook(Object[][] rows) throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("数据");
            for (int i = 0; i < rows.length; i++) {
                Row row = sheet.createRow(i);
                for (int j = 0; j < rows[i].length; j++) {
                    row.createCell(j).setCellValue(rows[i][j].toString());
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            workbook.write(out);
            return out.toByteArray();
        }
    }
}
