package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.module.system.dto.DictOption;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.module.techpack.dto.CraftContentVO;
import com.lingmao.scm.module.techpack.dto.CraftForm;
import com.lingmao.scm.module.techpack.dto.CraftTextForm;
import com.lingmao.scm.module.techpack.dto.CraftTextVO;
import com.lingmao.scm.module.techpack.dto.PublishProblem;
import com.lingmao.scm.module.techpack.dto.SizeChartRowForm;
import com.lingmao.scm.module.techpack.dto.SizeChartRowVO;
import com.lingmao.scm.module.techpack.entity.CraftSection;
import com.lingmao.scm.module.techpack.entity.CraftText;
import com.lingmao.scm.module.techpack.entity.PackStatus;
import com.lingmao.scm.module.techpack.entity.TechPack;
import com.lingmao.scm.module.techpack.mapper.CraftStandardMapper;
import com.lingmao.scm.module.techpack.mapper.CraftTextMapper;
import com.lingmao.scm.module.techpack.mapper.SizeChartRowMapper;
import com.lingmao.scm.module.techpack.mapper.SizeChartValueMapper;
import com.lingmao.scm.module.techpack.service.impl.CraftContents.Standard;
import com.lingmao.scm.module.techpack.service.impl.CraftContents.Validated;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 工艺单的保存校验、详情里的工艺说明（docs/api/01 §3.17.1）和生效前的四条提醒（RFC 033 §3.4） */
class CraftContentsTest {

    private static final List<String> SIZES = List.of("S", "M", "L", "XL");

    private final DictDataService dicts = mock(DictDataService.class);
    private final CraftTextMapper textMapper = mock(CraftTextMapper.class);
    private final CraftStandardMapper standardMapper = mock(CraftStandardMapper.class);
    private final SizeChartRowMapper rowMapper = mock(SizeChartRowMapper.class);
    private final CraftContents contents = new CraftContents(rowMapper, mock(SizeChartValueMapper.class), textMapper, standardMapper, dicts);
    private final Standard standard = standard();

    /**
     * 存的写法：数去掉多余的 0、"/"、只给一边的公差另一边 0、拆开只留有数的码；
     * 和公司标准一字不差的段、空的段不存；包装方式要在字典里
     */
    @Test
    void validate_normalizesAndDropsStandardTexts() {
        lenient().when(dicts.listByType(CraftContents.PACKING_DICT)).thenReturn(List.of(new DictOption("平铺", "FLAT", 1)));
        SizeChartRowForm chest = form("胸围", Map.of("S", 100.50, "M", "104", "L", "/"));
        chest.setTolPlus(new BigDecimal("1.0"));
        chest.setSplits(List.of("M", "XL", "7XL"));
        CraftForm form = new CraftForm();
        form.setSizeChart(List.of(chest));
        form.setTexts(List.of(text("CUT", "顺毛裁剪\r\n对条对格"), text("SEW", "针距 3cm 13 针"), text("DETAIL", "  "),
                text("NOTE", "注意色差")));
        form.setPackingMode("FLAT");

        Validated v = contents.validate(form, SIZES, standard);
        SizeChartRowVO row = v.rows().getFirst();
        assertThat(row.getValues()).containsExactly(Map.entry("S", new BigDecimal("100.5")), Map.entry("M", new BigDecimal("104")),
                Map.entry("L", "/"));
        assertThat(row.getTolPlus()).isEqualTo(new BigDecimal("1"));
        assertThat(row.getTolMinus()).isEqualTo(BigDecimal.ZERO);
        assertThat(row.getSplits()).containsExactly("M");
        assertThat(v.texts()).extracting(CraftText::getSection, CraftText::getContent)
                .containsExactly(tuple("SEW", "针距 3cm 13 针"), tuple("NOTE", "注意色差"));
        assertThat(v.packingMode()).isEqualTo("FLAT");

        form.setPackingMode("BOX");
        assertBiz(() -> contents.validate(form, SIZES, standard), 1000, "包装方式「BOX」不在字典里，请重新选");
    }

    /** 尺码组没有的码、同一部位两行（不分大小写全角半角）、超过 60 行：1000，说是哪个；段名不对、一段发两次 400 */
    @Test
    void validate_rejectsOutOfGroupDuplicateAndTooMany() {
        assertBiz(() -> contents.validate(chart(form("衣长", Map.of("S", 66, "7XL", 80, "175/86", 81))), SIZES, standard),
                ErrorCodes.BIZ_ERROR, "尺寸表里有尺码组没有的码：");
        assertBiz(() -> contents.validate(chart(form("Hip 臀围", Map.of()), form("ｈｉｐ  臀围", Map.of())), SIZES, standard),
                ErrorCodes.BIZ_ERROR, "尺寸表里「ｈｉｐ  臀围」写了两次，一个部位一行");
        List<SizeChartRowForm> many = new ArrayList<>(IntStream.range(0, 61).mapToObj(i -> form("部位" + i, Map.of())).toList());
        assertBiz(() -> contents.validate(chart(many.toArray(SizeChartRowForm[]::new)), SIZES, standard),
                ErrorCodes.BIZ_ERROR, "尺寸表最多 60 个部位，现在有 61 个");
        assertBiz(() -> contents.validate(chart(form("衣长", Map.of("S", 1000))), SIZES, standard),
                ErrorCodes.BIZ_ERROR, "「衣长」的 S 要写 0 到 1000 之间的数");
        assertBiz(() -> contents.validate(chart(form("衣长", Map.of("S", "66.123"))), SIZES, standard),
                ErrorCodes.BIZ_ERROR, "「衣长」的 S 要写 0 到 1000");

        CraftForm texts = new CraftForm();
        texts.setTexts(List.of(text("SEWING", "x")));
        assertBiz(() -> contents.validate(texts, SIZES, standard), 400, "工艺说明没有「SEWING」这一段");
        texts.setTexts(List.of(text("SEW", "x"), text("SEW", "y")));
        assertBiz(() -> contents.validate(texts, SIZES, standard), 400, "工艺说明「缝制要求」发了两次");
    }

    /** 详情：草稿里没存的段用现在的标准（standard = true），本款填的段没写是空；生效版照存的给，没存的是空、不用现在的标准 */
    @Test
    void view_draftUsesCurrentStandard_publishedUsesFrozen() {
        TechPack draft = pack(1L, PackStatus.DRAFT);
        when(textMapper.selectByPack(1L)).thenReturn(List.of(new CraftText(1L, "SEW", "本款的缝制", false)));
        CraftContentVO d = contents.view(draft, SIZES);
        assertThat(d.getTexts()).hasSize(11);
        assertThat(d.getTexts()).extracting(CraftTextVO::getSection, CraftTextVO::getContent, CraftTextVO::isStandard)
                .contains(tuple("CUT", "顺毛裁剪\n对条对格", true), tuple("SEW", "本款的缝制", false), tuple("DETAIL", "", false),
                        tuple("QUALITY", "", true));
        assertThat(d.getStandardTime()).isEqualTo(standard.time());

        TechPack published = pack(2L, PackStatus.EFFECTIVE);
        published.setCraftStandardTime(OffsetDateTime.parse("2026-12-01T10:00:00+08:00"));
        when(textMapper.selectByPack(2L)).thenReturn(List.of(new CraftText(2L, "CUT", "生效时的裁剪", true)));
        CraftContentVO p = contents.view(published, SIZES);
        assertThat(p.getTexts()).extracting(CraftTextVO::getSection, CraftTextVO::getContent, CraftTextVO::isStandard)
                .contains(tuple("CUT", "生效时的裁剪", true), tuple("SEW", "", false));
        assertThat(p.getStandardTime()).isEqualTo(published.getCraftStandardTime());
    }

    /**
     * 四条提醒都不拦生效：尺寸表空；能下单的码整列没填；码填了一部分（最多列 5 个名字）；部位工艺细则没写。
     * 整列没填、但不能下单（SKU 或颜色停用了）的码不提醒
     */
    @Test
    void checks_fourRemindersNonBlocking() {
        CraftContentVO empty = craft(List.of(), "");
        assertThat(CraftChecks.check(empty, SIZES, Set.of("S")))
                .extracting(PublishProblem::message, PublishProblem::kind, PublishProblem::blocking)
                .containsExactly(tuple("尺寸表是空的", "SIZE_CHART", false), tuple("部位工艺细则没写", "CRAFT_TEXT", false));

        List<SizeChartRowVO> rows = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            SizeChartRowVO r = new SizeChartRowVO();
            r.setPart("部位" + i);
            r.getValues().put("S", new BigDecimal(50 + i));
            if (i == 1) {
                r.getValues().put("M", new BigDecimal(60));
            }
            rows.add(r);
        }
        List<PublishProblem> problems = CraftChecks.check(craft(rows, "领口包边"), SIZES, Set.of("S", "M", "L"));
        assertThat(problems).extracting(PublishProblem::message).containsExactly(
                "M 还有 6 个部位没填：部位2、部位3、部位4、部位5、部位6 等",
                "L 能下单，但尺寸表没填，导出时不会有 L");
        assertThat(problems).allMatch(p -> !p.blocking()).extracting(PublishProblem::size).containsExactly("M", "L");
    }

    // ---------------------------------------------------------------- 工具

    private Standard standard() {
        Map<CraftSection, String> texts = new EnumMap<>(CraftSection.class);
        texts.put(CraftSection.CUT, "顺毛裁剪\n对条对格");
        texts.put(CraftSection.SEW, "针距 3cm 12 针");
        Standard s = new Standard(texts, OffsetDateTime.parse("2026-12-08T09:00:00+08:00"), 7L);
        List<com.lingmao.scm.module.techpack.entity.CraftStandardText> rows = new ArrayList<>();
        texts.forEach((k, v) -> {
            var t = new com.lingmao.scm.module.techpack.entity.CraftStandardText();
            t.setSection(k.name());
            t.setContent(v);
            t.setUpdateBy(7L);
            t.setUpdateTime(s.time());
            rows.add(t);
        });
        lenient().when(standardMapper.selectAll()).thenReturn(rows);
        lenient().when(rowMapper.selectList(org.mockito.ArgumentMatchers.any())).thenReturn(List.of());
        return s;
    }

    private static TechPack pack(long id, PackStatus status) {
        TechPack p = new TechPack();
        p.setId(id);
        p.setStatus(status);
        p.setStyleId(100L);
        return p;
    }

    private static CraftContentVO craft(List<SizeChartRowVO> rows, String detail) {
        CraftContentVO vo = new CraftContentVO();
        vo.setSizeChart(rows);
        vo.setTexts(List.of(new CraftTextVO("DETAIL", detail, false)));
        return vo;
    }

    private static SizeChartRowForm form(String part, Map<String, Object> values) {
        SizeChartRowForm f = new SizeChartRowForm();
        f.setPart(part);
        f.setValues(new LinkedHashMap<>(values));
        return f;
    }

    private static CraftForm chart(SizeChartRowForm... rows) {
        CraftForm f = new CraftForm();
        f.setSizeChart(List.of(rows));
        return f;
    }

    private static CraftTextForm text(String section, String content) {
        CraftTextForm t = new CraftTextForm();
        t.setSection(section);
        t.setContent(content);
        return t;
    }

    private static void assertBiz(Runnable action, int code, String messageStart) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.getCode()).isEqualTo(code);
            assertThat(e.getMessage()).startsWith(messageStart);
        });
    }
}
