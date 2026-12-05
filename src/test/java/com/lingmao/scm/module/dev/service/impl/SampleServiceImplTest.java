package com.lingmao.scm.module.dev.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.lingmao.scm.TestIdentity;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.seq.SerialNoGenerator;
import com.lingmao.scm.module.basic.entity.Color;
import com.lingmao.scm.module.basic.service.CategoryService;
import com.lingmao.scm.module.basic.service.ColorService;
import com.lingmao.scm.module.basic.service.SizeGroupService;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.biz.service.DocLogService;
import com.lingmao.scm.module.dev.dto.SampleColorInput;
import com.lingmao.scm.module.dev.dto.SampleCreatedVO;
import com.lingmao.scm.module.dev.dto.SampleSaveReq;
import com.lingmao.scm.module.dev.entity.Sample;
import com.lingmao.scm.module.dev.entity.SampleColor;
import com.lingmao.scm.module.dev.entity.SampleStatus;
import com.lingmao.scm.module.dev.entity.SampleStyle;
import com.lingmao.scm.module.dev.mapper.SampleColorMapper;
import com.lingmao.scm.module.dev.mapper.SampleMapper;
import com.lingmao.scm.module.dev.mapper.SampleStyleMapper;
import com.lingmao.scm.module.style.dto.StyleCreateReq;
import com.lingmao.scm.module.style.dto.StyleCreateResult;
import com.lingmao.scm.module.style.service.StyleService;
import com.lingmao.scm.module.system.dto.DictOption;
import com.lingmao.scm.module.system.service.DictDataService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 样衣（RFC 021 §3、§4，PRD §6.3） */
@ExtendWith(MockitoExtension.class)
class SampleServiceImplTest {

    private static final long USER = 7L;

    @Mock
    private SampleMapper sampleMapper;
    @Mock
    private SampleColorMapper colorMapper;
    @Mock
    private SampleStyleMapper sampleStyleMapper;
    @Mock
    private StyleService styleService;
    @Mock
    private CategoryService categoryService;
    @Mock
    private SizeGroupService sizeGroupService;
    @Mock
    private ColorService colorService;
    @Mock
    private DictDataService dictDataService;
    @Mock
    private AttachmentService attachmentService;
    @Mock
    private DocLogService docLogService;
    @Mock
    private SerialNoGenerator serialNoGenerator;

    private SampleServiceImpl service;

    @BeforeAll
    static void tableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Sample.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SampleStyle.class);
    }

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-30T02:00:00Z"), ZoneId.of("Asia/Shanghai"));
        service = new SampleServiceImpl(sampleMapper, colorMapper, sampleStyleMapper, styleService, categoryService, sizeGroupService,
                colorService, dictDataService, attachmentService, docLogService, serialNoGenerator, clock);
        TestIdentity.login(USER, List.of(SampleServiceImpl.EDIT, SampleServiceImpl.CONVERT, "data:all"));
    }

    @AfterEach
    void logout() {
        TestIdentity.clear();
    }

    /** 规则：编号 YY + 年月 + 4 位（按月流水）；来源不传是自主开发；颜色去重、按选的顺序 */
    @Test
    void create_monthlyCodeDefaultsSourceAndDedupesColors() {
        when(dictDataService.listByType("brand")).thenReturn(List.of(new DictOption("品牌", "B1", 1)));
        when(dictDataService.listByType("season")).thenReturn(List.of(new DictOption("秋", "AUTUMN", 1)));
        when(dictDataService.listByType("style_source")).thenReturn(List.of(new DictOption("自主开发", "OWN", 1)));
        when(colorService.byIds(List.of(5L, 6L))).thenReturn(Map.of(5L, color(5L), 6L, color(6L)));
        when(serialNoGenerator.next("YY2611", 4)).thenReturn("YY26110003");
        doAnswer(inv -> {
            ((Sample) inv.getArgument(0)).setId(41L);
            return 1;
        }).when(sampleMapper).insert(any(Sample.class));

        SampleSaveReq req = req();
        req.setColors(List.of(new SampleColorInput(5L, "样衣黑"), new SampleColorInput(6L, " ")));
        SampleCreatedVO vo = service.create(req);

        assertThat(vo).isEqualTo(new SampleCreatedVO(41L, "YY26110003"));
        ArgumentCaptor<Sample> saved = ArgumentCaptor.forClass(Sample.class);
        verify(sampleMapper).insert(saved.capture());
        assertThat(saved.getValue().getSource()).isEqualTo("OWN");
        assertThat(saved.getValue().getStatus()).isEqualTo(SampleStatus.DEVELOPING);
        ArgumentCaptor<SampleColor> colors = ArgumentCaptor.forClass(SampleColor.class);
        verify(colorMapper, times(2)).insert(colors.capture());
        assertThat(colors.getAllValues()).containsExactly(new SampleColor(41L, 5L, 1, "样衣黑"), new SampleColor(41L, 6L, 2, null));
        verify(docLogService).add(BizType.SAMPLE, 41L, "create", null, SampleStatus.DEVELOPING, null);
    }

    /** 规则（RFC 024 §9）：一个名字只指一个颜色——样衣里两个颜色不能同名，不能叫基础资料里别的颜色的名字；和基础资料同名当没改 */
    @Test
    void create_colorNamesMustTellColorsApart() {
        when(dictDataService.listByType("brand")).thenReturn(List.of(new DictOption("品牌", "B1", 1)));
        when(dictDataService.listByType("season")).thenReturn(List.of(new DictOption("秋", "AUTUMN", 1)));
        when(dictDataService.listByType("style_source")).thenReturn(List.of(new DictOption("自主开发", "OWN", 1)));
        when(colorService.byIds(List.of(5L, 6L))).thenReturn(Map.of(5L, color(5L), 6L, color(6L)));
        SampleSaveReq req = req();

        req.setColors(List.of(new SampleColorInput(5L, "色6"), new SampleColorInput(6L, null)));
        assertThatThrownBy(() -> service.create(req)).isInstanceOf(BizException.class).hasMessageContaining("C5 和 C6 都叫「色6」");

        when(colorService.byNames(List.of("色7"))).thenReturn(Map.of("色7", color(7L)));
        req.setColors(List.of(new SampleColorInput(5L, "色7"), new SampleColorInput(6L, null)));
        assertThatThrownBy(() -> service.create(req)).isInstanceOf(BizException.class).hasMessageContaining("「色7」是基础资料里的另一个颜色 C7");
        verify(sampleMapper, never()).insert(any(Sample.class));

        when(serialNoGenerator.next("YY2611", 4)).thenReturn("YY26110004");
        doAnswer(inv -> {
            ((Sample) inv.getArgument(0)).setId(42L);
            return 1;
        }).when(sampleMapper).insert(any(Sample.class));
        req.setColors(List.of(new SampleColorInput(5L, "色5"), new SampleColorInput(6L, "曜石黑")));
        service.create(req);
        ArgumentCaptor<SampleColor> colors = ArgumentCaptor.forClass(SampleColor.class);
        verify(colorMapper, times(2)).insert(colors.capture());
        assertThat(colors.getAllValues()).containsExactly(new SampleColor(42L, 5L, 1, null), new SampleColor(42L, 6L, 2, "曜石黑"));
    }

    /** 规则：淘汰要写原因；版本号对不上 1002 */
    @Test
    void eliminate_needsReasonAndCurrentVersion() {
        when(sampleMapper.lockById(9L)).thenReturn(sample(SampleStatus.DEVELOPING));

        assertThatThrownBy(() -> service.eliminate(9L, new DocActionReq(3, "  "))).hasMessageContaining("请写淘汰原因");
        assertThatThrownBy(() -> service.eliminate(9L, new DocActionReq(2, "不要了")))
                .isInstanceOf(BizException.class).extracting(e -> ((BizException) e).getCode()).isEqualTo(ErrorCodes.STATE_CHANGED);
        verify(sampleMapper, never()).update(any(), any());

        service.eliminate(9L, new DocActionReq(3, " 面料不行 "));
        verify(docLogService).add(BizType.SAMPLE, 9L, "eliminate", SampleStatus.DEVELOPING, SampleStatus.ELIMINATED, "面料不行");
    }

    /** 规则：已淘汰的不能转款（1002，先恢复）；开发中的转款照新建款式建，记下样衣编号和关联，样衣变已转款 */
    @Test
    void convert_eliminatedRejected_developingCreatesStyleAndLinks() {
        when(sampleMapper.lockById(9L)).thenReturn(sample(SampleStatus.ELIMINATED));
        StyleCreateReq styleReq = new StyleCreateReq();
        assertThatThrownBy(() -> service.convert(9L, styleReq))
                .isInstanceOf(BizException.class).extracting(e -> ((BizException) e).getCode()).isEqualTo(ErrorCodes.STATE_CHANGED);
        verify(styleService, never()).create(any());

        when(sampleMapper.lockById(9L)).thenReturn(sample(SampleStatus.DEVELOPING));
        when(styleService.create(styleReq)).thenReturn(new StyleCreateResult(50L, "FS2611300101", 4));
        StyleCreateResult r = service.convert(9L, styleReq);

        assertThat(r.code()).isEqualTo("FS2611300101");
        verify(styleService).linkSample(50L, "YY26110001");
        ArgumentCaptor<SampleStyle> link = ArgumentCaptor.forClass(SampleStyle.class);
        verify(sampleStyleMapper).insert(link.capture());
        assertThat(link.getValue().getSampleId()).isEqualTo(9L);
        assertThat(link.getValue().getStyleId()).isEqualTo(50L);
        verify(docLogService).add(BizType.SAMPLE, 9L, "convert", SampleStatus.DEVELOPING, SampleStatus.CONVERTED, "转成款式 FS2611300101");
    }

    /** 规则：恢复时转过款的回到已转款，没转过的回到开发中；转过款的不能删（只能淘汰） */
    @Test
    void restoreAndDelete_dependOnConvertedStyles() {
        when(sampleMapper.lockById(9L)).thenReturn(sample(SampleStatus.ELIMINATED));
        when(sampleStyleMapper.countBySample(9L)).thenReturn(2);

        service.restore(9L, new DocActionReq(3, null));
        verify(docLogService).add(eq(BizType.SAMPLE), eq(9L), eq("restore"), eq(SampleStatus.ELIMINATED), eq(SampleStatus.CONVERTED), isNull());

        assertThatThrownBy(() -> service.delete(9L))
                .isInstanceOf(BizException.class).extracting(e -> ((BizException) e).getCode()).isEqualTo(ErrorCodes.HAS_DOWNSTREAM);
        verify(sampleMapper, never()).deleteById(anyString());
    }

    private static SampleSaveReq req() {
        SampleSaveReq req = new SampleSaveReq();
        req.setName("IT 风衣样");
        req.setBrand("B1");
        req.setCategoryId(3L);
        req.setYear(2027);
        req.setSeason("AUTUMN");
        return req;
    }

    private static Sample sample(SampleStatus status) {
        Sample s = new Sample();
        s.setId(9L);
        s.setCode("YY26110001");
        s.setStatus(status);
        s.setVersion(3);
        s.setCreateBy(USER);
        return s;
    }

    private static Color color(long id) {
        Color c = new Color();
        c.setId(id);
        c.setCode("C" + id);
        c.setName("色" + id);
        c.setStatus(1);
        return c;
    }
}
