package com.lingmao.scm.module.techpack.service.impl;

import static org.assertj.core.api.Assertions.tuple;
import com.lingmao.scm.module.techpack.dto.CraftTextVO;
import com.lingmao.scm.module.techpack.dto.CraftContentVO;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.lingmao.scm.module.basic.dto.MaterialSkuRef;
import com.lingmao.scm.module.basic.entity.Color;
import com.lingmao.scm.module.basic.entity.MaterialSku;
import com.lingmao.scm.module.basic.entity.MaterialSource;
import com.lingmao.scm.module.basic.service.ColorService;
import com.lingmao.scm.module.basic.service.MaterialService;
import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.techpack.dto.MaterialStyleQuery;
import com.lingmao.scm.module.techpack.dto.MaterialStyleVO;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.biz.service.DocLogService;
import com.lingmao.scm.module.style.service.StyleService;
import com.lingmao.scm.module.system.service.UserService;
import com.lingmao.scm.module.techpack.dto.TechPackCostForm;
import com.lingmao.scm.module.techpack.dto.TechPackSaveReq;
import com.lingmao.scm.module.techpack.dto.PublishProblem;
import com.lingmao.scm.module.techpack.entity.PackStage;
import com.lingmao.scm.module.techpack.entity.BomSkuMode;
import com.lingmao.scm.module.techpack.entity.PackStatus;
import com.lingmao.scm.module.techpack.entity.TechPack;
import com.lingmao.scm.module.techpack.mapper.TechPackMapper;
import com.lingmao.scm.security.LoginUser;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TechPackServiceImplTest {

    @Mock
    private TechPackMapper techPackMapper;
    @Mock
    private PackOwners packOwners;
    @Mock
    private PackContent packContent;
    @Mock private TechPackFiles techPackFiles;
    @Mock private StyleService styleService;
    @Mock private MaterialService materialService;
    @Mock private ColorService colorService;
    @Mock private UserService userService;
    @Mock private PackForms packForms;
    @Mock private PackBomAccess packBomAccess;
    @Mock private AttachmentService attachmentService;
    @Mock private DocLogService docLogService;
    @Mock private CraftContents craftContents;

    @InjectMocks
    private TechPackServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), TechPack.class);
    }

    @AfterEach void logout() { SecurityContextHolder.clearContext(); }

    /** 款式都在我的品类线里（RFC 013 §2 的 404 另有集成测试） */
    @BeforeEach void styleVisible() { lenient().when(styleService.visible(anyLong())).thenReturn(true); }

    /** RFC 031 §2：物料颜色来自 SKU，和配料对应的款色无关；无颜色 SKU 的 id、色值都是 null */
    @Test
    void detail_includesMaterialSkuColorAndHex() {
        TechPack pack = new TechPack();
        pack.setId(3L);
        pack.setStyleId(100L);
        pack.setStatus(PackStatus.EFFECTIVE);
        when(techPackMapper.selectById(3L)).thenReturn(pack);
        when(packOwners.context(pack)).thenReturn(PackFixtures.ctx());
        var material = PackFixtures.material(5L, "FABRIC", "1", "1", null);
        var item = PackFixtures.item(5L, BomSkuMode.BY_COLOR, "1", "0", "1", MaterialSource.PURCHASE);
        var row = PackFixtures.row(item, List.of(PackFixtures.sku(PackFixtures.KHAKI, null, 51L, null),
                PackFixtures.sku(PackFixtures.BLACK, null, 52L, null)), List.of());
        when(packContent.load(3L)).thenReturn(new PackContent.Content(List.of(row), List.of()));
        when(materialService.materialRefs(any())).thenReturn(List.of(material));
        Color materialColor = new Color();
        materialColor.setId(31L);
        materialColor.setCode("WH");
        materialColor.setName("本白");
        materialColor.setHex("#F5F5DC");
        MaterialSku colored = new MaterialSku();
        colored.setId(51L);
        colored.setColorId(31L);
        MaterialSku uncolored = new MaterialSku();
        uncolored.setId(52L);
        when(materialService.skuRefs(any())).thenReturn(List.of(MaterialSkuRef.of(colored, material, materialColor),
                MaterialSkuRef.of(uncolored, material, null)));
        Color styleColor = new Color();
        styleColor.setHex("#C3B091");
        when(colorService.byIds(any())).thenReturn(Map.of(PackFixtures.KHAKI, styleColor));

        var skus = service.detail(3L).getBomItems().getFirst().getSkus();

        assertThat(skus).hasSize(2);
        assertThat(skus.getFirst().getColorId()).isEqualTo(PackFixtures.KHAKI);
        assertThat(skus.getFirst().getColorHex()).isEqualTo("#C3B091");
        assertThat(skus.getFirst().getSkuColorId()).isEqualTo(31L);
        assertThat(skus.getFirst().getSkuColorName()).isEqualTo("本白");
        assertThat(skus.getFirst().getSkuColorHex()).isEqualTo("#F5F5DC");
        assertThat(skus.get(1).getColorId()).isEqualTo(PackFixtures.BLACK);
        assertThat(skus.get(1).getSkuColorId()).isNull();
        assertThat(skus.get(1).getSkuColorHex()).isNull();
    }

    @Test
    void materialStyles_usesStyleScopeAndSignedMainImages() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser(1L, "test"), null,
                List.of(new SimpleGrantedAuthority("line:FOOTWEAR"))));
        MaterialStyleQuery query = new MaterialStyleQuery();
        query.setKeyword("A1 B2");
        MaterialStyleVO draft = new MaterialStyleVO(); draft.setStyleId(42L); draft.setPackId(7L);
        MaterialStyleVO effective = new MaterialStyleVO(); effective.setStyleId(42L); effective.setPackId(6L);
        Page<MaterialStyleVO> page = new Page<>(1, 20, 2); page.setRecords(List.of(draft, effective));
        when(techPackMapper.selectMaterialStylePage(any(), eq(9L), eq(query), eq(List.of("A1", "B2")),
                argThat(lines -> lines.canSee("FOOTWEAR") && !lines.canSee("APPAREL")))).thenReturn(page);
        AttachmentVO image = new AttachmentVO(1L, "/files/style.jpg?sig=test", null, "主图", 10L);
        when(styleService.mainImages(List.of(42L))).thenReturn(Map.of(42L, image));

        var result = service.materialStyles(9L, query);

        verify(materialService).materialRefs(List.of(9L));
        assertThat(result.getTotal()).isEqualTo(2);
        assertThat(result.getList()).extracting(MaterialStyleVO::getImage).containsExactly(image, image);
        verify(styleService).mainImages(List.of(42L));
    }

    @Test
    void materialStyles_missingMaterial_returns404BeforeQueryingReferences() {
        when(materialService.materialRefs(List.of(9L))).thenThrow(new BizException(404, "物料不存在"));

        assertThatThrownBy(() -> service.materialStyles(9L, new MaterialStyleQuery()))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(404);
        verify(techPackMapper, never()).selectMaterialStylePage(any(), anyLong(), any(), any(), any());
        verify(styleService, never()).mainImages(any());
    }

    @Test void save_unauthorizedCostIsIgnoredBeforeContentConversion() {
        saveCost(false, new TechPackCostForm(), false);
    }

    @Test void save_authorizedNullKeepsCost_andExplicitEmptyCanClear() {
        saveCost(true, null, false);
        org.mockito.Mockito.clearInvocations(packContent, techPackFiles);
        saveCost(true, new TechPackCostForm(), true);
    }

    private void saveCost(boolean authorized, TechPackCostForm cost, boolean withCost) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser(1L, "test"), null,
                authorized ? List.of(new SimpleGrantedAuthority("techpack:cost:query")) : List.of()));
        TechPack p = new TechPack(); p.setId(3L); p.setStyleId(100L); p.setStatus(PackStatus.DRAFT);
        when(techPackMapper.selectById(3L)).thenReturn(p);
        when(packOwners.of(p)).thenReturn(PackFixtures.owner(null));
        when(packOwners.context(PackFixtures.owner(null))).thenReturn(PackFixtures.ctx());
        TechPackSaveReq req = new TechPackSaveReq(); req.setVersionLock(0); req.setCost(cost);
        PackContent.Content content = new PackContent.Content(List.of(), List.of());
        when(packForms.toContent(req, PackFixtures.ctx().sizes())).thenAnswer(inv -> {
            if (!authorized) assertThat(req.getCost()).isNull();
            return content;
        });
        when(techPackMapper.update(any(TechPack.class), any())).thenReturn(1);
        assertThat(service.save(3L, req)).isEqualTo(1);
        verify(packContent).clear(3L, withCost);
        verify(packContent).write(3L, content, withCost);
        verify(techPackFiles).replace(3L, null);
    }

    /** 规则（RFC 012 §5.4）：复制到换了尺码组的新款，新款没有的尺码、颜色的配料格子和分码用量去掉，其余照旧 */
    @Test
    void fit_dropsSizesAndColorsTheNewStyleLacks() {
        var item = PackFixtures.item(1L, com.lingmao.scm.module.techpack.entity.BomSkuMode.BY_COLOR_SIZE, null, "0", null,
                com.lingmao.scm.module.basic.entity.MaterialSource.PURCHASE);
        PackContent.BomRow row = PackFixtures.row(item,
                List.of(PackFixtures.sku(7L, "S", 71L, null), PackFixtures.sku(7L, "M", 72L, null), PackFixtures.sku(8L, "M", 82L, null)),
                List.of(PackFixtures.size("S", "1.1"), PackFixtures.size("M", "1.2")));
        PackContent.Content content = new PackContent.Content(List.of(row), List.of());

        PackContent.BomRow fitted = TechPackServiceImpl.fit(content, List.of("M", "L"), List.of(7L)).bom().getFirst();

        assertThat(fitted.item()).isSameAs(item);
        assertThat(fitted.skus()).extracting(com.lingmao.scm.module.techpack.entity.BomItemSku::getMaterialSkuId).containsExactly(72L);
        assertThat(fitted.sizes()).extracting(com.lingmao.scm.module.techpack.entity.BomItemSize::getSizeCode).containsExactly("M");
    }

    /** 规则（docs/api/01 §3.4）：款式停用了不能建资料包（1000，说是停用了），什么都不插 */
    @Test
    void create_disabledStyle_rejected() {
        when(packOwners.style(100L)).thenReturn(PackFixtures.owner("款式 FS001 已经停用了，资料包不能再建、改、生效"));

        assertThatThrownBy(() -> service.create(100L))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(ErrorCodes.BIZ_ERROR);
                    assertThat(e.getMessage()).contains("已经停用了");
                });
        verify(techPackMapper, never()).insert(any(TechPack.class));
    }

    /** 规则：同阶段已经有草稿 → 1000，提示改那一版 */
    @Test
    void create_draftExists_rejected() {
        when(packOwners.style(100L)).thenReturn(PackFixtures.owner(null));
        TechPack draft = new TechPack();
        draft.setVersion(3);
        draft.setStatus(PackStatus.DRAFT);
        when(techPackMapper.selectOne(any())).thenReturn(draft);

        assertThatThrownBy(() -> service.create(100L))
                .isInstanceOf(BizException.class).hasMessage("生产 BOM 已经有草稿 V3，改那一版就行");
        verify(techPackMapper, never()).insert(any(TechPack.class));
    }

    /** 规则：已作废的版本不能删、不能修订（1002，按钮是按旧状态显示的） */
    @Test
    void voided_cannotRemoveOrRevise() {
        TechPack voided = new TechPack();
        voided.setId(9L);
        voided.setStyleId(100L);
        voided.setStatus(PackStatus.VOIDED);
        voided.setStage(PackStage.PROD);
        when(techPackMapper.lockById(9L)).thenReturn(voided);

        for (Runnable action : List.<Runnable>of(() -> service.delete(9L), () -> service.revise(9L))) {
            assertThatThrownBy(action::run)
                    .isInstanceOfSatisfying(BizException.class, e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.STATE_CHANGED));
        }
        verify(packContent, never()).clear(any(Long.class), any(Boolean.class));
    }

    /** 规则（RFC 026 §1）：生效前检查照生效的规则查已保存的内容、一次列全，不改什么；不是草稿返回空清单，不去读物料清单 */
    @Test
    void publishCheck_listsDraftProblems_andSkipsOtherStatuses() {
        TechPack draft = new TechPack();
        draft.setId(9L);
        draft.setStyleId(100L);
        draft.setStatus(PackStatus.DRAFT);
        draft.setStage(PackStage.PROD);
        draft.setVersion(2);
        when(techPackMapper.selectById(9L)).thenReturn(draft);
        when(packOwners.context(draft)).thenReturn(PackFixtures.ctx());
        when(packContent.loadBom(9L)).thenReturn(List.of());
        CraftContentVO craft = new CraftContentVO();
        craft.setSizeChart(List.of());
        craft.setTexts(List.of(new CraftTextVO("DETAIL", "", false)));
        when(craftContents.view(eq(draft), any())).thenReturn(craft);
        when(styleService.orderInfos(any())).thenReturn(Map.of());

        // 物料清单的拦生效；工艺单的两条是提醒（RFC 033 §3.4），排在后面
        assertThat(service.publishCheck(9L)).extracting(PublishProblem::message, PublishProblem::blocking, PublishProblem::kind)
                .containsExactly(tuple("V2 起要写本版说明", true, "BOM_ROW"), tuple("物料清单是空的", true, "BOM_ROW"),
                        tuple("尺寸表是空的", false, "SIZE_CHART"), tuple("部位工艺细则没写", false, "CRAFT_TEXT"));
        verify(techPackMapper, never()).updateById(any(TechPack.class));

        TechPack effective = new TechPack();
        effective.setId(10L);
        effective.setStyleId(100L);
        effective.setStatus(PackStatus.EFFECTIVE);
        when(techPackMapper.selectById(10L)).thenReturn(effective);

        assertThat(service.publishCheck(10L)).isEmpty();
        verify(packContent, never()).loadBom(10L);
    }
}
