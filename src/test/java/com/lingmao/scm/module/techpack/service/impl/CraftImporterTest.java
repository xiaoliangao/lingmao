package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.module.basic.dto.SizeGroupVO;
import com.lingmao.scm.module.basic.service.SizeGroupService;
import com.lingmao.scm.module.system.dto.DictOption;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.module.techpack.dto.CraftImportVO;
import com.lingmao.scm.module.techpack.dto.CraftStandardFromExcelVO;
import com.lingmao.scm.module.techpack.dto.CraftTextVO;
import com.lingmao.scm.module.techpack.entity.CraftSection;
import com.lingmao.scm.module.techpack.service.impl.CraftContents.Standard;
import com.lingmao.scm.module.techpack.service.impl.CraftSheetReader.Value;
import com.lingmao.scm.security.LoginUser;
import org.apache.poi.ss.usermodel.Workbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

/**
 * 认工艺单（RFC 033 §3.1、§3.5、§4.2，docs/api/01 §3.17.2）：表在代码里拼，款号、部位、数都是编的
 */
class CraftImporterTest {

    private static final List<String> LETTERS = List.of("S", "M", "L", "XXL");
    private static final Standard NO_STANDARD = new Standard(Map.of(), null, null);

    private final SizeGroupService sizeGroups = mock(SizeGroupService.class);
    private final DictDataService dicts = mock(DictDataService.class);
    private final CraftImporter importer = new CraftImporter(sizeGroups, dicts);

    @BeforeEach
    void setUp() {
        lenient().when(dicts.listByType(CraftContents.PACKING_DICT))
                .thenReturn(List.of(new DictOption("平铺", "FLAT", 1), new DictOption("挂装", "HANGING", 1)));
        lenient().when(sizeGroups.getById(anyLong())).thenAnswer(i -> new SizeGroupVO(i.getArgument(0), "款式的尺码组", null, 1, List.of()));
        login("style:style:edit", "style:style:remove", "basic:basics:add");
    }

    @AfterEach
    void logout() {
        SecurityContextHolder.clearContext();
    }

    /**
     * 尺码横排：标题里取款号款名；公差四种写法（数字、±、+/- 两边、只写 +）都认，"约1"读不出来；合并格算每个码；
     * 公式的尾巴去掉；"/" 是没有这个部位、"21cm" 认、"约22" 不是数；空部位、没名字的行不导；尺码推荐表不认；
     * 2XL 和款式尺码组的 XXL 对得上，按款式的写法给
     */
    @Test
    void horizontal_partsTolerancesMergesAndSkippedRows() {
        Workbook wb = new CraftBooks().sheet("工艺单")
                .row(0, 0, "TS101 测试短袖")
                .row(1, 0, "部位", "S", "M", "L", "2XL", "公差", "测量方法")
                .row(2, 0, "衣长", "=66.1+0.000000001", 68, 70, 72, 1, "后中量")
                .row(3, 0, "胸围（cm）", 100, 104, 108, 112, "±2")
                .row(4, 0, "肩宽", 44, null, 46, 48, "+1/-0.5").merge(4, 1, 4, 2)
                .row(5, 0, "袖长", "/", 20, "21cm", "约22", "-0.5/+1")
                .row(6, 0, null, 10, 11, 12, 13)
                .row(7, 0, null, null, null, null, null, "±0.5")
                .row(8, 0, "领宽")
                .row(9, 0, "下摆", 50, 52, 54, 56, "+0.5")
                .row(10, 0, "袖口", 15, 16, 17, 18, "约1")
                .row(13, 0, "尺码推荐")
                .row(14, 0, "尺码", "S", "M", "L", "XL")
                .row(15, 0, "身高", "155-160", "160-165", "165-170", "170-175")
                .build();

        CraftImportVO vo = importer.parse(wb, "随便.xlsx", null, new CraftImporter.Target("TS101", 1L, LETTERS), NO_STANDARD);

        assertThat(vo.getTables()).hasSize(1);
        assertThat(vo.getDirection()).isEqualTo("H");
        assertThat(vo.getCode()).isEqualTo("TS101");
        assertThat(vo.getName()).isEqualTo("测试短袖");
        assertThat(vo.getSizeChart()).extracting(CraftImportVO.Row::getPart)
                .containsExactly("衣长", "胸围", "肩宽", "袖长", "下摆", "袖口");
        Map<String, CraftImportVO.Row> rows = new LinkedHashMap<>();
        vo.getSizeChart().forEach(r -> rows.put(r.getPart(), r));

        assertThat(rows.get("衣长").getValues()).containsEntry("S", new BigDecimal("66.1")).containsEntry("XXL", new BigDecimal("72"));
        assertThat(rows.get("衣长").getMethod()).isEqualTo("后中量");
        assertThat(rows.get("肩宽").getValues()).containsEntry("S", new BigDecimal("44")).containsEntry("M", new BigDecimal("44"));
        assertThat(rows.get("肩宽").getMerged()).containsExactly("M");
        assertThat(rows.get("袖长").getValues()).containsEntry("S", "/").containsEntry("L", new BigDecimal("21")).doesNotContainKey("XXL");
        assertThat(rows.get("袖长").getBad()).containsEntry("XXL", "约22");
        assertThat(vo.getSizeChart()).extracting(CraftImportVO.Row::getPart, CraftImportVO.Row::getTolPlus, CraftImportVO.Row::getTolMinus)
                .contains(tuple("衣长", new BigDecimal("1"), new BigDecimal("1")),
                        tuple("胸围", new BigDecimal("2"), new BigDecimal("2")),
                        tuple("肩宽", new BigDecimal("1"), new BigDecimal("0.5")),
                        tuple("袖长", new BigDecimal("1"), new BigDecimal("0.5")),
                        tuple("下摆", new BigDecimal("0.5"), BigDecimal.ZERO));
        assertThat(rows.get("袖口").isTolBad()).isTrue();
        assertThat(rows.get("袖口").getTolText()).isEqualTo("约1");
        assertThat(rows.get("袖口").getTolPlus()).isNull();

        assertThat(vo.getSizeGroup().getStatus()).isEqualTo("MATCH");
        assertThat(vo.getSizeGroup().getSizes()).containsExactly("S", "M", "L", "XXL");
        assertThat(vo.getSizeGroup().getBaseSize()).isEqualTo("M");   // 没标基码取中间偏前那个
        assertThat(vo.getNotes()).extracting(CraftImportVO.Note::getText)
                .anyMatch(t -> t.equals("空着的部位没导：领宽"))
                .anyMatch(t -> t.startsWith("没有部位名的没导：第 7 行、第 8 行（只有公差 ±0.5）"))
                .anyMatch(t -> t.contains("袖长 XXL「约22」"))
                .anyMatch(t -> t.contains("袖口「约1」"))
                .anyMatch(t -> t.startsWith("1 格是合并单元格读出来的"));
    }

    /**
     * 尺码竖排：一行一个号型、一列一个部位；标了基码的就是基码；合并格往下算到号型的最后一行，合到公差行的那截不算公差。
     * 表里 170/88、款式的是 170/88A：对不上，找到码一样的另一个尺码组；有改款式、删款式两个权限才能一步换
     */
    @Test
    void vertical_mergeStopsAtToleranceRow_otherGroupFound() {
        Workbook wb = verticalBook();
        List<String> styleSizes = List.of("160/80A", "165/84A", "170/88A", "175/92A");
        lenient().when(sizeGroups.options()).thenReturn(List.of(
                new SizeGroupVO(1L, "上衣 A", "170/88A", 1, styleSizes),
                new SizeGroupVO(5L, "上衣 大", "170/88", 1, List.of("155/76", "160/80", "165/84", "170/88", "175/92")),
                new SizeGroupVO(4L, "上衣", "170/88", 1, List.of("160/80", "165/84", "170/88", "175/92"))));

        CraftImportVO vo = importer.parse(wb, "x.xlsx", null, new CraftImporter.Target("TS202", 1L, styleSizes), NO_STANDARD);

        assertThat(vo.getDirection()).isEqualTo("V");
        assertThat(vo.getSizeGroup().getSizes()).containsExactly("160/80", "165/84", "170/88", "175/92");
        assertThat(vo.getSizeGroup().getBaseSize()).isEqualTo("170/88");
        Map<String, CraftImportVO.Row> rows = new LinkedHashMap<>();
        vo.getSizeChart().forEach(r -> rows.put(r.getPart(), r));
        assertThat(rows.keySet()).containsExactly("衣长", "胸围", "肩宽");
        assertThat(rows.get("胸围").getValues()).containsEntry("165/84", new BigDecimal("92"));
        assertThat(rows.get("胸围").getMerged()).containsExactly("165/84");
        assertThat(rows.get("肩宽").getValues()).containsEntry("175/92", new BigDecimal("46"));
        assertThat(rows.get("肩宽").getTolPlus()).isNull();   // 合并格合到了公差行：公差那格不算 46
        assertThat(rows.get("衣长").getTolPlus()).isEqualByComparingTo("1");
        assertThat(rows.get("衣长").getMethod()).isEqualTo("后中量");

        assertThat(vo.getSizeGroup().getStatus()).isEqualTo("OTHER_GROUP");
        assertThat(vo.getSizeGroup().getGroupId()).isEqualTo(4L);   // 码一模一样的优先
        assertThat(vo.getSizeGroup().getExtra()).containsExactly("160/80", "165/84", "170/88", "175/92");
        assertThat(vo.getSizeGroup().isCanSwitch()).isTrue();

        login("style:style:edit");
        assertThat(importer.parse(verticalBook(), "x.xlsx", null, new CraftImporter.Target("TS202", 1L, styleSizes), NO_STANDARD)
                .getSizeGroup().isCanSwitch()).isFalse();
    }

    /** 系统里没有装得下的尺码组：NO_GROUP，有建尺码组权限的能建 */
    @Test
    void noGroup_canCreateOnlyWithPermission() {
        lenient().when(sizeGroups.options()).thenReturn(List.of(new SizeGroupVO(1L, "款式的", "M", 1, LETTERS)));
        CraftImportVO vo = importer.parse(simpleBook("TS303 测试", "M", "L", "XL", "3XL"), "x.xlsx", null,
                new CraftImporter.Target("TS303", 1L, LETTERS), NO_STANDARD);
        assertThat(vo.getSizeGroup().getStatus()).isEqualTo("NO_GROUP");
        assertThat(vo.getSizeGroup().getExtra()).containsExactly("XL", "3XL");
        assertThat(vo.getSizeGroup().isCanCreate()).isTrue();

        login();
        assertThat(importer.parse(simpleBook("TS303 测试", "M", "L", "XL", "3XL"), "x.xlsx", null,
                new CraftImporter.Target("TS303", 1L, LETTERS), NO_STANDARD).getSizeGroup().isCanCreate()).isFalse();
    }

    /** 一页上并排两张表：默认用页上第一张，另一张列出来（带款号）；table=1 换成第二张，款号对不上提醒 */
    @Test
    void twoTablesSideBySide_defaultFirst_tableOneSwitches() {
        Workbook wb = new CraftBooks().sheet("两款")
                .row(0, 0, "TS301 左边的款").row(0, 6, "TS302 右边的款")
                .row(1, 0, "部位", "S", "M", "L").row(1, 6, "部位", "M", "L", "XL")
                .row(2, 0, "衣长", 60, 62, 64).row(2, 6, "衣长", 70, 72, 74)
                .row(3, 0, "胸围", 90, 94, 98).row(3, 6, "胸围", 100, 104, 108)
                .build();
        CraftImporter.Target target = new CraftImporter.Target("TS301", 1L, List.of("S", "M", "L", "XL"));

        CraftImportVO first = importer.parse(wb, "x.xlsx", null, target, NO_STANDARD);
        assertThat(first.getTables()).extracting(CraftImportVO.Table::getIndex, CraftImportVO.Table::getCode)
                .containsExactly(tuple(0, "TS301"), tuple(1, "TS302"));
        assertThat(first.getTable()).isZero();
        assertThat(first.getCode()).isEqualTo("TS301");
        assertThat(first.getSizeGroup().getSizes()).containsExactly("S", "M", "L");
        // 另一张只在 tables 里（页面一张一行、带"换成这张"），notes 不重复写
        assertThat(first.getNotes()).extracting(CraftImportVO.Note::getText).noneMatch(t -> t.contains("TS302"));

        CraftImportVO second = importer.parse(wb, "x.xlsx", 1, target, NO_STANDARD);
        assertThat(second.getTable()).isEqualTo(1);
        assertThat(second.getCode()).isEqualTo("TS302");
        assertThat(second.getSizeGroup().getSizes()).containsExactly("M", "L", "XL");
        assertThat(second.getSizeChart().getFirst().getValues()).containsEntry("M", new BigDecimal("70"));
        assertThat(second.getNotes()).extracting(CraftImportVO.Note::getLevel, CraftImportVO.Note::getText)
                .contains(tuple("warn", "这份像是另一款的工艺单：表里的款号是 TS302，这一款是 TS301"));
    }

    /** 表上方没有款号：从文件名取（导出的"款号-V2-工艺单-草稿.xlsx"去掉版本）；都没有是 null */
    @Test
    void codeFromFileNameWhenNoTitle() {
        CraftImportVO vo = importer.parse(simpleBook(null, "S", "M", "L"), "TS909 测试外套工艺单.xlsx", null,
                new CraftImporter.Target("TS909", 1L, LETTERS), NO_STANDARD);
        assertThat(vo.getCode()).isEqualTo("TS909");
        assertThat(vo.getName()).isEqualTo("测试外套");
        assertThat(importer.parse(simpleBook(null, "S", "M", "L"), "TS909-V2-工艺单-草稿.xlsx", null,
                new CraftImporter.Target("TS909", 1L, LETTERS), NO_STANDARD).getCode()).isEqualTo("TS909");
        assertThat(importer.parse(simpleBook(null, "S", "M", "L"), "新款外套.xlsx", null,
                new CraftImporter.Target("TS909", 1L, LETTERS), NO_STANDARD).getCode()).isNull();
    }

    /** 工艺说明按段名认；和公司标准一字不差（换行写法不同也算）的标 standard；打了 √ 的包装方式换成字典的值 */
    @Test
    void textsMarkStandardAndPacking() {
        Workbook wb = new CraftBooks().sheet("车间缝制")
                .row(0, 0, "裁剪要求：", "顺毛裁剪\r\n对条对格")
                .row(1, 0, "缝制要求", "针距 3cm 12 针")
                .row(2, 0, "部位工艺细则", "领口包边 0.6cm")
                .row(3, 0, "平铺", "√", "挂装")
                .build();
        Map<CraftSection, String> std = new EnumMap<>(CraftSection.class);
        std.put(CraftSection.CUT, "顺毛裁剪\n对条对格");
        std.put(CraftSection.SEW, "针距 3cm 13 针");
        CraftImportVO vo = importer.parse(wb, "x.xlsx", null, new CraftImporter.Target("TS101", 1L, LETTERS),
                new Standard(std, null, null));

        assertThat(vo.getSizeChart()).isEmpty();
        assertThat(vo.getNotes()).extracting(CraftImportVO.Note::getLevel).first().isEqualTo("warn");
        assertThat(vo.getTexts()).extracting(CraftTextVO::getSection, CraftTextVO::getContent, CraftTextVO::isStandard)
                .containsExactly(tuple("CUT", "顺毛裁剪\n对条对格", true), tuple("SEW", "针距 3cm 12 针", false),
                        tuple("DETAIL", "领口包边 0.6cm", false));
        assertThat(vo.getPackingMode()).isEqualTo("FLAT");

        CraftStandardFromExcelVO fromExcel = importer.standardTexts(wb);
        assertThat(fromExcel.getTexts()).extracting(t -> t.getSection()).containsExactly("CUT", "SEW");   // 每款自己填的段不取
        assertThat(fromExcel.getNotes()).extracting(CraftImportVO.Note::getText).anyMatch(t -> t.startsWith("没找到："));
    }

    /** 同身高的号型只在第一个写了数：沿用上一码；这个码整列都空的不补；字母码不补 */
    @Test
    void fillSameHeight_onlyHaoxingWithDataInColumn() {
        List<String> sizes = List.of("170/88", "170/92", "175/92", "175/96");
        Map<String, Value> a = new LinkedHashMap<>(Map.of("170/88", v(60), "175/92", v(62)));
        Map<String, Value> b = new LinkedHashMap<>(Map.of("170/88", v(60), "170/92", v(61), "175/92", v(63)));
        assertThat(CraftImporter.fillSameHeight(sizes, List.of(a, b))).isEqualTo(1);
        assertThat(a.keySet()).containsExactly("170/88", "170/92", "175/92");
        assertThat(a.get("170/92").filled()).isTrue();
        assertThat(a.get("170/92").value()).isEqualTo(new BigDecimal("60"));

        Map<String, Value> c = new LinkedHashMap<>(Map.of("S", v(1), "L", v(3)));
        Map<String, Value> d = new LinkedHashMap<>(Map.of("S", v(1), "M", v(2), "L", v(3)));
        assertThat(CraftImporter.fillSameHeight(List.of("S", "M", "L"), List.of(c, d))).isZero();
        assertThat(c).doesNotContainKey("M");
    }

    /** 码的规整：全角、空白、大小写、XXL = 2XL，去掉基码的标记；超过 99.99 的公差算读不出来 */
    @Test
    void normSizeAndTolLimits() {
        assertThat(CraftSheetReader.normSize("ｘｘｌ")).isEqualTo("2XL");
        assertThat(CraftSheetReader.normSize(" 170／88a (基码)")).isEqualTo("170/88A");
        assertThat(CraftSheetReader.isSize("均码")).isFalse();
        assertThat(CraftSheetReader.parseTol("±100").bad()).isEqualTo("±100");
        assertThat(CraftSheetReader.parseTol(" ")).isNull();
    }

    // ---------------------------------------------------------------- 表

    private static Workbook verticalBook() {
        return new CraftBooks().sheet("尺寸")
                .row(0, 0, "TS202 测试上衣")
                .row(1, 0, "号型", "衣长", "胸围", "肩宽")
                .row(2, 0, "160/80", 64, 92, 42)
                .row(3, 0, "165/84", 66, null, 43).merge(2, 2, 3, 2)
                .row(4, 0, "170/88(基码)", 68, 96, 44)
                .row(5, 0, "175/92", 70, 100, 46).merge(5, 3, 6, 3)
                .row(6, 0, "公差", 1, "±1")
                .row(7, 0, "测量方法", "后中量")
                .build();
    }

    private static Workbook simpleBook(String title, String... sizes) {
        Object[] head = Stream.concat(Stream.of("部位"), Stream.of(sizes)).toArray();
        Object[] a = new Object[sizes.length + 1];
        Object[] b = new Object[sizes.length + 1];
        a[0] = "衣长";
        b[0] = "胸围";
        for (int i = 0; i < sizes.length; i++) {
            a[i + 1] = 60 + 2 * i;
            b[i + 1] = 90 + 4 * i;
        }
        CraftBooks book = new CraftBooks().sheet("Sheet1");
        if (title != null) {
            book.row(0, 0, title);
        }
        return book.row(1, 0, head).row(2, 0, a).row(3, 0, b).build();
    }

    private static Value v(int n) {
        return new Value(new BigDecimal(n), null, false, false);
    }

    private static void login(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser(1L, "jti"), null,
                Stream.of(authorities).map(SimpleGrantedAuthority::new).toList()));
    }
}
