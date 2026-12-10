package com.lingmao.scm.module.basic.service.impl;

import com.lingmao.scm.common.excel.ImportPreview;
import com.lingmao.scm.common.excel.ImportPreviewOptions;
import com.lingmao.scm.common.excel.ImportPreviewRow;
import com.lingmao.scm.common.excel.ImportPreviewSheet;
import com.lingmao.scm.common.excel.ImportSourceColumn;
import com.lingmao.scm.common.excel.ImportTableForm;
import com.lingmao.scm.common.excel.ImportSource;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.excel.Excel;
import com.lingmao.scm.common.excel.ImportError;
import com.lingmao.scm.common.excel.ImportResult;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.seq.SerialNoGenerator;
import com.lingmao.scm.config.TradeFeature;
import com.lingmao.scm.module.basic.entity.Color;
import com.lingmao.scm.module.basic.entity.Material;
import com.lingmao.scm.module.basic.entity.MaterialCategory;
import com.lingmao.scm.module.basic.entity.MaterialSku;
import com.lingmao.scm.module.basic.mapper.ColorMapper;
import com.lingmao.scm.module.basic.mapper.MaterialCategoryMapper;
import com.lingmao.scm.module.basic.mapper.MaterialMapper;
import com.lingmao.scm.module.basic.mapper.MaterialSkuMapper;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.entity.Attachment;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.biz.service.DocLogService;
import com.lingmao.scm.module.system.dto.DictOption;
import com.lingmao.scm.module.system.dto.FileVO;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.module.system.service.FileService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 领猫两张表能导；表头不认识报错；分类对不上整批不导；颜色没有就建、进提示；客供改成自购、进提示（RFC 003 §9、§16） */
@ExtendWith(MockitoExtension.class)
class MaterialImportTest {

    private static final String[] MATERIAL_HEADERS = {"物料类型", "物料分类", "季节", "物料编码", "物料来源", "物料名称", "单位",
            "门幅", "创建人", "产地", "面料功能", "是否带吊牌"};
    private static final String[] SKU_HEADERS = {"物料编码", "物料SKU编码", "颜色编码", "颜色名称", "规格名称"};

    @Mock
    private MaterialMapper materialMapper;
    @Mock
    private MaterialSkuMapper materialSkuMapper;
    @Mock
    private MaterialCategoryMapper materialCategoryMapper;
    @Mock
    private ColorMapper colorMapper;
    @Mock
    private DictDataService dictDataService;
    @Mock
    private SerialNoGenerator serialNoGenerator;
    @Mock
    private DocLogService docLogService;
    @Mock
    private FileService fileService;
    @Mock
    private AttachmentService attachmentService;

    private MaterialImport materialImport;

    @BeforeAll
    static void initTableInfo() {
        for (Class<?> c : List.of(Material.class, MaterialSku.class, MaterialCategory.class, Color.class)) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), c);
        }
    }

    @BeforeEach
    void setUp() {
        materialImport = new MaterialImport(materialMapper, materialSkuMapper, materialCategoryMapper, colorMapper,
                dictDataService, new MaterialCodes(serialNoGenerator, materialMapper, new com.lingmao.scm.TestCodeRules(java.time.Clock.systemDefaultZone()), materialCategoryMapper),
                new TradeFeature(false), docLogService, com.lingmao.scm.DirectFileImports.INSTANCE,
                fileService, attachmentService);
        lenient().when(dictDataService.listByType("material_type")).thenReturn(List.of(new DictOption("面料", "FABRIC", 1)));
        lenient().when(dictDataService.listByType("unit")).thenReturn(List.of(new DictOption("米", "M", 1)));
        lenient().when(dictDataService.listByType("season")).thenReturn(List.of(new DictOption("夏", "SUMMER", 1)));
        lenient().when(materialCategoryMapper.selectList(isNull())).thenReturn(List.of(
                category(1L, null, 1, null, "面料"), category(5L, 1L, 2, "ML", "梭织")));
        lenient().when(colorMapper.selectList(any())).thenReturn(List.of(color(11L, "KQ", "卡其")));
        AtomicLong ids = new AtomicLong(100);
        lenient().doAnswer(inv -> {
            inv.<Material>getArgument(0).setId(ids.incrementAndGet());
            return 1;
        }).when(materialMapper).insert(any(Material.class));
        lenient().doAnswer(inv -> {
            inv.<Color>getArgument(0).setId(ids.incrementAndGet());
            return 1;
        }).when(colorMapper).insert(any(Color.class));
        // 没提到的查询（已有的物料编码、SKU 码，颜色重名）Mockito 默认返回空列表、false：都没有
    }

    /**
     * 规则：领猫的"物料信息" + "物料信息SKU"能导。领猫的编码存成领猫编码，系统编码按分类码 + 流水另发（RFC 012 §4.2），
     * SKU 码照新编码拼，领猫的 SKU 编码存成 SKU 的领猫编码；三级路径对前两级、完整路径进附加属性；
     * 没有 SKU 行的物料建一个码等于物料编码的 SKU；颜色 ZQ 系统里没有，新建并进提示；客供按自购导、进提示；
     * 面料功能、是否带吊牌进正式字段
     */
    @Test
    void importFile_lingmaoTwoSheets() throws IOException {
        Map<String, Object[][]> sheets = new LinkedHashMap<>();
        sheets.put("物料信息", new Object[][]{MATERIAL_HEADERS,
                {"面料", "面料>梭织", "夏季", "ML0007", "自购", "全棉府绸", "米", 145, "张三", "广东", "防水", "是"},
                {"面料", "面料 > 梭织 > 府绸", null, "ML0012", "客供", "涤纶里布", "米", 0, null, null, null, null}});
        when(serialNoGenerator.nextSeq("ML")).thenReturn(101, 102);
        sheets.put("物料信息SKU", new Object[][]{SKU_HEADERS,
                {"ML0007", "ML0007-KQ", "KQ", "卡其", null},
                {"ML0007", null, "zq", "藏青", null}});

        ImportResult result = materialImport.importFile(ImportSource.file(xlsx(sheets)));

        assertThat(result.total()).isEqualTo(2);
        assertThat(result.notes()).extracting(ImportError::message).anySatisfy(m -> assertThat(m).contains("颜色 ZQ 系统里没有，按「ZQ 藏青」新建了"));
        assertThat(result.notes()).extracting(ImportError::message).anySatisfy(m -> assertThat(m).contains("第 3 行的物料来源「客供」按「自购」导入"));

        ArgumentCaptor<Material> materials = ArgumentCaptor.captor();
        verify(materialMapper, times(2)).insert(materials.capture());
        Material first = materials.getAllValues().get(0);
        Material second = materials.getAllValues().get(1);
        assertThat(first.getCode()).isEqualTo("ML0101");
        assertThat(first.getLegacyCode()).isEqualTo("ML0007");
        assertThat(first.getFabricFunction()).isEqualTo("防水");
        assertThat(first.getWithTag()).isTrue();
        assertThat(second.getCode()).isEqualTo("ML0102");
        assertThat(second.getWithTag()).isNull();
        assertThat(first.getCategoryId()).isEqualTo(5L);
        assertThat(first.getSeason()).isEqualTo("SUMMER");
        assertThat(first.getMaterialType()).isEqualTo("FABRIC");
        assertThat(first.getStockUnit()).isEqualTo("M");
        assertThat(first.getWidthCm()).isEqualByComparingTo("145");
        assertThat(first.getLegacyAttrs()).containsEntry("产地", "广东").doesNotContainKeys("面料功能", "是否带吊牌");
        assertThat(second.getDefaultSource()).isEqualTo("PURCHASE");
        assertThat(second.getWidthCm()).isNull();                                  // 领猫没填导出 0，当没填
        assertThat(second.getLegacyAttrs()).containsEntry("物料分类", "面料 > 梭织 > 府绸");

        ArgumentCaptor<Color> color = ArgumentCaptor.captor();
        verify(colorMapper).insert(color.capture());
        assertThat(color.getValue().getCode()).isEqualTo("ZQ");
        ArgumentCaptor<MaterialSku> skus = ArgumentCaptor.captor();
        verify(materialSkuMapper, times(3)).insert(skus.capture());
        assertThat(skus.getAllValues()).extracting(MaterialSku::getCode).containsExactly("ML0101-KQ", "ML0101-ZQ", "ML0102");
        assertThat(skus.getAllValues()).extracting(MaterialSku::getLegacyCode).containsExactly("ML0007-KQ", null, "ML0012");
        assertThat(skus.getAllValues().get(0).getColorId()).isEqualTo(11L);
        assertThat(skus.getAllValues().get(1).getColorId()).isEqualTo(color.getValue().getId());
        assertThat(skus.getAllValues().get(2).getColorId()).isNull();
        verify(serialNoGenerator, never()).raiseTo(any(), anyInt());
    }

    /**
     * 规则（Q31，甲方 11-17）：损耗按整列判断写法。"默认损耗"不是 0 的都在 1 和 2 之间，按系数导（1.03 → 3%）、进提示；
     * "采购损耗"有 3、5，按百分数原样导。单看 1.5 分不清，所以 1.5 和 3 混在一列时按百分数
     */
    @Test
    void importFile_lossAsFactorOrPercent() throws IOException {
        Map<String, Object[][]> sheets = new LinkedHashMap<>();
        sheets.put("物料信息", new Object[][]{{"物料类型", "物料分类", "物料编码", "物料名称", "单位", "默认损耗", "采购损耗"},
                {"面料", "面料>梭织", "ML0007", "全棉府绸", "米", 1.03, 3},
                {"面料", "面料>梭织", "ML0008", "涤纶里布", "米", 1.05, 5},
                {"面料", "面料>梭织", "ML0009", "罗纹", "米", 0, 0}});

        ImportResult result = materialImport.importFile(ImportSource.file(xlsx(sheets)));

        ArgumentCaptor<Material> materials = ArgumentCaptor.captor();
        verify(materialMapper, times(3)).insert(materials.capture());
        assertThat(materials.getAllValues()).extracting(Material::getDefaultLossPct)
                .usingElementComparator(BigDecimal::compareTo).containsExactly(new BigDecimal("3"), new BigDecimal("5"), BigDecimal.ZERO);
        assertThat(materials.getAllValues()).extracting(Material::getReservePct)
                .usingElementComparator(BigDecimal::compareTo).containsExactly(new BigDecimal("3"), new BigDecimal("5"), BigDecimal.ZERO);
        assertThat(result.notes()).extracting(ImportError::message)
                .anySatisfy(m -> assertThat(m).contains("「默认损耗」这一列的数都在 1 和 2 之间，按系数导入"))
                .noneSatisfy(m -> assertThat(m).contains("「采购损耗」"));

        assertThat(MaterialImport.factorColumn(List.of(new BigDecimal("1.5"), new BigDecimal("3")))).isFalse();
        assertThat(MaterialImport.factorColumn(List.of(BigDecimal.ONE, BigDecimal.ZERO))).isFalse();   // 全是 1：当 1%
    }

    /**
     * 规则（RFC 034）：不认识的列不拦，预览里列成"没用上的列"；预览跑完整个检查，但不写库、不存图片
     */
    @Test
    void preview_unknownColumnListed_writesNothing() throws IOException {
        Map<String, Object[][]> sheets = new LinkedHashMap<>();
        sheets.put("物料信息", new Object[][]{{"图片", "物料类型", "物料分类", "物料编码", "物料名称", "单位", "瞎写的列"},
                {null, "面料", "面料>梭织", "ML0007", "全棉府绸", "米", "x"}});

        ImportPreview preview = materialImport.preview(ImportSource.preview(xlsx(sheets, Map.of("物料信息", new int[][]{{1, 'a'}})),
                ImportPreviewOptions.AUTO));

        assertThat(preview.errors()).isEmpty();
        ImportPreviewSheet main = preview.sheets().getFirst();
        assertThat(main.name()).isEqualTo("物料信息");
        assertThat(main.headerRow()).isEqualTo(1);
        assertThat(main.columns()).contains(new ImportSourceColumn(6, "瞎写的列", null), new ImportSourceColumn(3, "物料编码", "物料编码"));
        assertThat(main.rows()).singleElement().satisfies(row -> assertThat(row.cells()).containsEntry("物料名称", "全棉府绸"));
        assertThat(preview.sheets()).extracting(ImportPreviewSheet::name)
                .containsExactly("物料信息", "物料信息SKU", "物料信息多单位", "物料信息多供应商", "物料信息多供应商多单位");
        assertThat(preview.notes()).extracting(ImportPreview.Note::text).anySatisfy(t -> assertThat(t).contains("没用上的列：瞎写的列"))
                .anySatisfy(t -> assertThat(t).startsWith("文件里有 1 张图片：表没改过、按原文件导入，图片一起导进来"));
        verify(materialMapper, never()).insert(any(Material.class));
        verify(materialSkuMapper, never()).insert(any(MaterialSku.class));
        verify(fileService, never()).save(any(), any());
        verify(serialNoGenerator, never()).nextSeq(any());
    }

    /**
     * 规则（RFC 034 §4）：页面上发回来的 JSON 表（就是预览认出来的行）和同样内容的文件导出来一样：同样的物料、SKU、颜色
     */
    @Test
    void importTable_sameAsFile() throws IOException {
        Map<String, Object[][]> sheets = new LinkedHashMap<>();
        sheets.put("物料信息", new Object[][]{MATERIAL_HEADERS,
                {"面料", "面料>梭织", "夏季", "ML0007", "自购", "全棉府绸", "米", 145, "张三", "广东", "防水", "是"},
                {"面料", "面料 > 梭织 > 府绸", null, "ML0012", "客供", "涤纶里布", "米", 0, null, null, null, null}});
        sheets.put("物料信息SKU", new Object[][]{SKU_HEADERS,
                {"ML0007", "ML0007-KQ", "KQ", "卡其", null},
                {"ML0007", null, "zq", "藏青", null}});
        when(serialNoGenerator.nextSeq("ML")).thenReturn(101, 102, 101, 102);

        ImportResult fromFile = materialImport.importFile(ImportSource.file(xlsx(sheets)));
        ImportPreview preview = materialImport.preview(ImportSource.preview(xlsx(sheets), ImportPreviewOptions.AUTO));
        ImportResult fromTable = materialImport.importFile(ImportSource.table(new ImportTableForm(preview.sheets().stream()
                .map(sheet -> new ImportTableForm.Sheet(sheet.name(), sheet.rows())).toList(), Map.of())));

        assertThat(fromTable).isEqualTo(fromFile);
        ArgumentCaptor<Material> materials = ArgumentCaptor.captor();
        verify(materialMapper, times(4)).insert(materials.capture());
        assertThat(materials.getAllValues().subList(2, 4)).usingRecursiveFieldByFieldElementComparatorIgnoringFields("id")
                .isEqualTo(materials.getAllValues().subList(0, 2));
        ArgumentCaptor<MaterialSku> skus = ArgumentCaptor.captor();
        verify(materialSkuMapper, times(6)).insert(skus.capture());
        assertThat(skus.getAllValues().subList(3, 6)).usingRecursiveFieldByFieldElementComparatorIgnoringFields("id", "materialId", "colorId")
                .isEqualTo(skus.getAllValues().subList(0, 3));
    }

    /**
     * 规则（RFC 034 §2.3）：JSON 表有一处不对整批不导，1003 的问题带表名、表里带的行号、字段名，页面按它标回格子
     */
    @Test
    void importTable_invalid_1003WithRowAndFieldWritesNothing() {
        ImportTableForm form = new ImportTableForm(List.of(
                new ImportTableForm.Sheet("物料信息", List.of(
                        new ImportPreviewRow(3, Map.of("物料类型", "面料", "物料分类", "面料>梭织", "物料编码", "ML0007",
                                "物料名称", "全棉府绸", "单位", "米")),
                        new ImportPreviewRow(4, Map.of("物料类型", "面料", "物料分类", "面料>梭织", "物料编码", "ML0008",
                                "物料名称", "府绸", "单位", "米", "门幅", "宽"))))), Map.of());

        BizException e = catchThrowableOfType(BizException.class, () -> materialImport.importFile(ImportSource.table(form)));

        assertThat(e.getCode()).isEqualTo(ErrorCodes.IMPORT_INVALID);
        assertThat(errors(e)).containsExactly(new ImportError("物料信息", 4, "门幅", "要填数字"));
        verify(materialMapper, never()).insert(any(Material.class));
        assertThatThrownBy(() -> materialImport.importFile(ImportSource.table(new ImportTableForm(List.of(
                new ImportTableForm.Sheet("物料信息", List.of(new ImportPreviewRow(3, Map.of("乱写", "x"))))), Map.of()))))
                .isInstanceOf(BizException.class).hasMessage("「物料信息」这张表里「乱写」不是这个导入的字段");
    }

    /** 两个单位都空时仍返回带行列的 1003，不能在采购单位回退处抛空指针。 */
    @Test
    void importFile_missingBothUnits_reportsRowAndWritesNothing() throws IOException {
        Map<String, Object[][]> sheets = new LinkedHashMap<>();
        sheets.put("物料信息", new Object[][]{{"物料类型", "物料分类", "物料编码", "物料名称", "单位", "采购单位"},
                {"面料", "面料>梭织", "ML0007", "测试面料", null, null}});
        BizException e = catchThrowableOfType(BizException.class, () -> materialImport.importFile(ImportSource.file(xlsx(sheets))));
        assertThat(e.getCode()).isEqualTo(ErrorCodes.IMPORT_INVALID);
        assertThat(errors(e)).anySatisfy(error -> {
            assertThat(error.row()).isEqualTo(2);
            assertThat(error.column()).isEqualTo("单位");
        });
        verify(materialMapper, never()).insert(any(Material.class));
        verify(materialSkuMapper, never()).insert(any(MaterialSku.class));
    }

    /** 规则（甲方 11-21）：吊牌名称（领猫没有这一列）跟着"是否带吊牌"：填"是"的存下来；填"否"还写了名称，报出这一行这一列，整批不导 */
    @Test
    void importFile_tagNamesNeedWithTag() throws IOException {
        String[] headers = {"物料类型", "物料分类", "物料编码", "物料名称", "单位", "是否带吊牌", "吊牌名称"};
        Map<String, Object[][]> ok = new LinkedHashMap<>();
        ok.put("物料信息", new Object[][]{headers, {"面料", "面料>梭织", "ML0007", "全棉府绸", "米", "是", "coolmax 吊牌"}});
        when(serialNoGenerator.nextSeq("ML")).thenReturn(101);

        materialImport.importFile(ImportSource.file(xlsx(ok)));

        ArgumentCaptor<Material> material = ArgumentCaptor.captor();
        verify(materialMapper).insert(material.capture());
        assertThat(material.getValue().getWithTag()).isTrue();
        assertThat(material.getValue().getTagNames()).isEqualTo("coolmax 吊牌");

        Map<String, Object[][]> bad = new LinkedHashMap<>();
        bad.put("物料信息", new Object[][]{headers, {"面料", "面料>梭织", "ML0008", "涤纶里布", "米", "否", "coolmax 吊牌"}});
        BizException e = catchThrowableOfType(BizException.class, () -> materialImport.importFile(ImportSource.file(xlsx(bad))));
        assertThat(e.getCode()).isEqualTo(ErrorCodes.IMPORT_INVALID);
        assertThat(errors(e)).singleElement().satisfies(err -> {
            assertThat(err.row()).isEqualTo(2);
            assertThat(err.column()).isEqualTo("吊牌名称");
        });
        verify(materialMapper).insert(any(Material.class));   // 还是第一次那一条
    }

    /** 规则：有一行的分类对不上，整批不导（别的行对得上也不导），报出是哪一行 */
    @Test
    void importFile_categoryNotFound_wholeBatchRejected() throws IOException {
        Map<String, Object[][]> sheets = new LinkedHashMap<>();
        sheets.put("物料信息", new Object[][]{{"物料类型", "物料分类", "物料编码", "物料名称", "单位"},
                {"面料", "面料>梭织", "ML0007", "全棉府绸", "米"},
                {"面料", "辅料>纽扣", "NK0001", "树脂扣", "米"}});

        BizException e = catchThrowableOfType(BizException.class, () -> materialImport.importFile(ImportSource.file(xlsx(sheets))));

        assertThat(e.getCode()).isEqualTo(ErrorCodes.IMPORT_INVALID);
        assertThat(errors(e)).singleElement().satisfies(err -> {
            assertThat(err.row()).isEqualTo(3);
            assertThat(err.message()).contains("物料分类「辅料>纽扣」系统里没有");
        });
        verify(materialMapper, never()).insert(any(Material.class));
        verify(serialNoGenerator, never()).raiseTo(any(), any(Integer.class));
    }

    @SuppressWarnings("unchecked")
    private static List<ImportError> errors(BizException e) {
        return (List<ImportError>) e.getData();
    }

    /**
     * 规则：领猫"图片"列里的图，浮在哪一行就挂到那一行建的物料、SKU 上（附件 IMAGE，第一张是主图）；
     * 一样的图只存一份文件；落在空行上的不导、进提示；写库前就存好文件，写库时只挂引用
     */
    @Test
    void importFile_imagesFollowTheirRows() throws IOException {
        Map<String, Object[][]> sheets = new LinkedHashMap<>();
        sheets.put("物料信息", new Object[][]{{"图片", "物料类型", "物料分类", "物料编码", "物料名称", "单位"},
                {null, "面料", "面料>梭织", "ML0007", "全棉府绸", "米"},
                {null, "面料", "面料>梭织", "ML0012", "涤纶里布", "米"}});
        sheets.put("物料信息SKU", new Object[][]{{"图片", "物料编码", "物料SKU编码", "颜色编码", "颜色名称"},
                {null, "ML0007", "ML0007-KQ", "KQ", "卡其"}});
        when(serialNoGenerator.nextSeq("ML")).thenReturn(101, 102);
        AtomicLong files = new AtomicLong();
        when(fileService.save(anyString(), any())).thenAnswer(inv -> {
            long n = files.incrementAndGet();
            return new FileVO("/files/2026/11/" + n + ".png", "/files/2026/11/" + n + "_s.png", inv.getArgument(0), 3);
        });
        AtomicLong skuIds = new AtomicLong(500);
        doAnswer(inv -> {
            inv.<MaterialSku>getArgument(0).setId(skuIds.incrementAndGet());
            return 1;
        }).when(materialSkuMapper).insert(any(MaterialSku.class));

        // ML0007 那一行两张（第二张和 SKU 那张是同一张图），ML0012 没有图，第 6 行是空行
        ImportResult result = materialImport.importFile(ImportSource.file(xlsx(sheets, Map.of(
                "物料信息", new int[][]{{1, 'a'}, {1, 'b'}, {5, 'z'}},
                "物料信息SKU", new int[][]{{1, 'b'}}))));

        // a、b 两个文件：b 在物料、SKU 上各挂一次只存一份，空行上的 z 不存
        verify(fileService, times(2)).save(anyString(), any());
        ArgumentCaptor<List<AttachmentReq>> materialImages = ArgumentCaptor.captor();
        verify(attachmentService).replace(eq(BizType.MATERIAL), eq(101L), eq(Attachment.IMAGE), materialImages.capture());
        assertThat(materialImages.getValue()).extracting(AttachmentReq::getName).containsExactly("ML0007.png", "ML0007.png");
        assertThat(materialImages.getValue()).extracting(AttachmentReq::getUrl).doesNotHaveDuplicates();
        ArgumentCaptor<List<AttachmentReq>> skuImages = ArgumentCaptor.captor();
        verify(attachmentService).replace(eq(BizType.MATERIAL_SKU), eq(501L), eq(Attachment.IMAGE), skuImages.capture());
        assertThat(skuImages.getValue()).singleElement().satisfies(img -> {
            assertThat(img.getName()).isEqualTo("ML0007-KQ.png");
            assertThat(img.getUrl()).isEqualTo(materialImages.getValue().get(1).getUrl());
        });
        verify(attachmentService, never()).replace(eq(BizType.MATERIAL), eq(102L), any(), any());
        assertThat(result.notes()).extracting(ImportError::message)
                .anySatisfy(m -> assertThat(m).contains("图片一起导入了 3 张"))
                .anySatisfy(m -> assertThat(m).contains("这一行没有数据，图片没导"));
    }

    /**
     * 规则：图本身坏了（打不开、太大）的那张不导、进提示，别的照常导；SKU 行上只有坏图的，不给它挂空列表（不清掉已有的图）。
     * 存储忙（429）、登记冲突（409）是整批的事，照旧报错
     */
    @Test
    void importFile_brokenImage_skippedWithNote() throws IOException {
        Map<String, Object[][]> sheets = new LinkedHashMap<>();
        sheets.put("物料信息", new Object[][]{{"图片", "物料类型", "物料分类", "物料编码", "物料名称", "单位"},
                {null, "面料", "面料>梭织", "ML0007", "全棉府绸", "米"}});
        sheets.put("物料信息SKU", new Object[][]{{"图片", "物料编码", "物料SKU编码", "颜色编码", "颜色名称"},
                {null, "ML0007", "ML0007-KQ", "KQ", "卡其"}});
        when(serialNoGenerator.nextSeq("ML")).thenReturn(101);
        when(fileService.save(anyString(), any())).thenAnswer(inv -> {
            if (inv.<byte[]>getArgument(1)[0] == 'a') throw new BizException("图片打不开：内容坏了，或者和扩展名不是一种格式");
            return new FileVO("/files/2026/11/b.png", "/files/2026/11/b_s.png", inv.getArgument(0), 3);
        });

        ImportResult result = materialImport.importFile(ImportSource.file(xlsx(sheets, Map.of(
                "物料信息", new int[][]{{1, 'a'}, {1, 'b'}},
                "物料信息SKU", new int[][]{{1, 'a'}}))));

        ArgumentCaptor<List<AttachmentReq>> images = ArgumentCaptor.captor();
        verify(attachmentService).replace(eq(BizType.MATERIAL), eq(101L), eq(Attachment.IMAGE), images.capture());
        assertThat(images.getValue()).extracting(AttachmentReq::getUrl).containsExactly("/files/2026/11/b.png");
        verify(attachmentService, never()).replace(eq(BizType.MATERIAL_SKU), anyLong(), any(), any()); // SKU 行只有坏图：不挂空列表
        assertThat(result.notes()).extracting(ImportError::message)
                .anySatisfy(m -> assertThat(m).contains("图片打不开（坏了或者太大），没导"))
                .anySatisfy(m -> assertThat(m).contains("图片一起导入了 1 张"));

        for (int code : new int[]{429, 409}) {
            doThrow(new BizException(code, "存储那边的问题")).when(fileService).save(anyString(), any());
            assertThatThrownBy(() -> materialImport.importFile(ImportSource.file(xlsx(sheets, Map.of("物料信息", new int[][]{{1, 'b'}})))))
                    .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(code));
        }
    }

    /** 带图片的文件：images 是 工作表名 → {行（从 0 数，表头是 0）, 图片内容的第一个字节}，图片都放在第 0 列 */
    /** RFC 028 #3：显式领猫规格编号仍原样采用，不套页面规格码字符规则或自动重新计算。 */
    @Test
    void importFile_preservesExplicitLegacySpecCode() throws IOException {
        Map<String, Object[][]> sheets = new LinkedHashMap<>();
        sheets.put("物料信息", new Object[][]{{"物料类型", "物料分类", "物料编码", "物料名称", "单位"},
                {"面料", "面料>梭织", "ML0007", "多维规格布", "米"}});
        sheets.put("物料信息SKU", new Object[][]{{"物料编码", "物料SKU编码", "规格名称", "规格编号"},
                {"ML0007", "legacy-sku", "40cm×50cm", "old*Spec"}});
        when(serialNoGenerator.nextSeq("ML")).thenReturn(101);
        materialImport.importFile(ImportSource.file(xlsx(sheets)));
        ArgumentCaptor<MaterialSku> sku = ArgumentCaptor.captor();
        verify(materialSkuMapper).insert(sku.capture());
        assertThat(sku.getValue().getSpecCode()).isEqualTo("old*Spec");
        assertThat(sku.getValue().getSpec()).isEqualTo("40cm×50cm");
        assertThat(sku.getValue().getLegacyCode()).isEqualTo("legacy-sku");
        assertThat(sku.getValue().getCode()).isEqualTo("ML0101-old*Spec");
        verify(materialSkuMapper, never()).update(any(MaterialSku.class), any());
    }

    private static MockMultipartFile xlsx(Map<String, Object[][]> sheets, Map<String, int[][]> images) throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook(xlsx(sheets).getInputStream())) {
            images.forEach((name, placed) -> {
                var drawing = workbook.getSheet(name).createDrawingPatriarch();
                for (int[] p : placed) {
                    var anchor = workbook.getCreationHelper().createClientAnchor();
                    anchor.setRow1(p[0]);
                    anchor.setRow2(p[0] + 1);
                    anchor.setCol2(1);
                    drawing.createPicture(anchor, workbook.addPicture(new byte[]{(byte) p[1], 1, 2},
                            org.apache.poi.ss.usermodel.Workbook.PICTURE_TYPE_PNG));
                }
            });
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            workbook.write(out);
            return new MockMultipartFile("file", "物料.xlsx", Excel.CONTENT_TYPE, out.toByteArray());
        }
    }

    /** 现做一个几张表的 .xlsx：表名 → 行（第一行是表头） */
    private static MockMultipartFile xlsx(Map<String, Object[][]> sheets) throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            sheets.forEach((name, rows) -> {
                Sheet sheet = workbook.createSheet(name);
                for (int i = 0; i < rows.length; i++) {
                    Row row = sheet.createRow(i);
                    for (int j = 0; j < rows[i].length; j++) {
                        Object v = rows[i][j];
                        if (v instanceof Number n) {
                            row.createCell(j).setCellValue(n.doubleValue());
                        } else if (v != null) {
                            row.createCell(j).setCellValue(v.toString());
                        }
                    }
                }
            });
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            workbook.write(out);
            return new MockMultipartFile("file", "物料.xlsx", Excel.CONTENT_TYPE, out.toByteArray());
        }
    }

    private static MaterialCategory category(Long id, Long parentId, int level, String code, String name) {
        MaterialCategory c = new MaterialCategory();
        c.setId(id);
        c.setParentId(parentId);
        c.setLevel(level);
        c.setCode(code);
        c.setName(name);
        c.setStatus(1);
        return c;
    }

    private static Color color(Long id, String code, String name) {
        Color c = new Color();
        c.setId(id);
        c.setCode(code);
        c.setName(name);
        c.setStatus(1);
        return c;
    }
}
