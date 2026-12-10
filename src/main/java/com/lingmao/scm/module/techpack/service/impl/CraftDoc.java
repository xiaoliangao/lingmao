package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.module.techpack.dto.CraftTextVO;
import com.lingmao.scm.module.techpack.dto.SizeChartRowVO;
import com.lingmao.scm.module.techpack.entity.CraftSection;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 导出用的数据（RFC 033 §4.1、§7，docs/api/01 §3.17.3）：Excel（CraftExcelWriter）和 PDF（模板 pdf/craft-sheet.html）都照它画，
 * 不在两处各排一遍。三页：尺寸表、车间缝制、后道；每页的表都排成"格子"（第几行第几列、合几行几列、什么样子）。
 * <ul>
 *   <li>尺寸表：整列空着的码去掉（"/" 算有）；码数超过 8 竖排（一行一个码，公差、测量方法是最后两行），否则横排；
 *       同一部位挨着的码数一样合成一格，拆开过的码（splits）不和前一个合；基码那一格有底色</li>
 *   <li>车间缝制、后道：A 列组名、B 列项目、C–K 合成一格写内容；每段都列，没写的留空；只有一项、项目名和组名一样的（注意）A、B 合成一格</li>
 * </ul>
 */
record CraftDoc(String title, String headLine, boolean draft, String fileBase, List<String> sizes, String baseSize,
                boolean vertical, int partCount, Grid sizeTable, List<Page> pages) {

    /** 码数超过它就竖排 */
    static final int MAX_HORIZONTAL = 8;
    /** 文字页的列数：A 组名、B 项目、C–K 内容 */
    static final int TEXT_COLS = 11;

    /** 一格。kind：head 表头、base 基码表头、part 部位名、value 尺寸、tol 公差、method 测量方法、group 组名、label 项目、text 内容、empty 空表 */
    record Cell(int row, int col, int rowSpan, int colSpan, String text, String kind) {
    }

    /**
     * 一张表：rows × cols 个格子，被合并盖住的不在 cells 里。headerRows 是表头几行（PDF 每页重复）。
     * widths 是列宽（字符数，Excel 照它，PDF 按比例）；heights 是行高（磅，null = 自动）
     */
    record Grid(int rows, int cols, int headerRows, List<Cell> cells, List<Integer> widths, List<Float> heights) {

        /** 按行分好，给 PDF 模板一行一行画 */
        List<List<Cell>> byRow() {
            Map<Integer, List<Cell>> rows = cells.stream().collect(Collectors.groupingBy(Cell::row));
            List<List<Cell>> out = new ArrayList<>();
            for (int r = 0; r < this.rows; r++) {
                out.add(rows.getOrDefault(r, List.of()).stream().sorted(Comparator.comparingInt(Cell::col)).toList());
            }
            return out;
        }

        List<List<Cell>> head() {
            return byRow().subList(0, headerRows);
        }

        List<List<Cell>> body() {
            return byRow().subList(headerRows, rows);
        }

        /** 每列占的百分比（PDF） */
        List<String> percents() {
            int total = widths.stream().mapToInt(Integer::intValue).sum();
            return widths.stream().map(w -> String.format("%.2f%%", w * 100.0 / total)).toList();
        }
    }

    /** 车间缝制、后道这种文字页 */
    record Page(String title, Grid grid) {
    }

    /** 表头那一行的字段 */
    record Head(String title, String code, String name, String aliasName, String sampleNo, String version, String sizeGroup,
                String baseSize, String author, String date, boolean draft) {
    }

    /** 车间缝制、后道两页的分组（照原来的工艺单）；PACK 是包装方式 */
    private static final List<Map.Entry<String, List<Map.Entry<String, List<String>>>>> TEXT_PAGES = List.of(
            Map.entry("车间缝制", List.of(Map.entry("车间缝制\n裁剪", List.of("CUT", "SEW", "DETAIL", "QUALITY")),
                    Map.entry("注意", List.of("NOTE")))),
            Map.entry("后道", List.of(Map.entry("锁钉\n后道", List.of("BUTTON", "PRESS")),
                    Map.entry("洗唛\n烫标", List.of("LABEL", "LABEL_POS", "HEAT_LABEL")),
                    Map.entry("包装", List.of("PACK", "PACK_NOTE")),
                    Map.entry("注意", List.of("NOTE")))));
    static final String PACK = "PACK";

    /**
     * @param groupSizes 尺码组的码，按顺序（草稿是款式现在的，生效版是快照）
     * @param rows       尺寸表
     * @param texts      工艺说明 11 段（用标准的已经是标准的字）
     * @param packing    包装方式的名字（平铺），没选是 null
     */
    static CraftDoc build(Head head, List<String> groupSizes, List<SizeChartRowVO> rows, List<CraftTextVO> texts, String packing) {
        List<String> sizes = groupSizes.stream().filter(s -> rows.stream().anyMatch(r -> r.getValues().get(s) != null)).toList();
        boolean vertical = sizes.size() > MAX_HORIZONTAL;
        Grid table = vertical ? vertical(sizes, head.baseSize(), rows) : horizontal(sizes, head.baseSize(), rows);
        Map<String, String> byKey = texts.stream().collect(Collectors.toMap(CraftTextVO::getSection,
                t -> t.getContent() == null ? "" : t.getContent(), (a, b) -> a));
        byKey.put(PACK, packing == null ? "" : packing);
        List<Page> pages = TEXT_PAGES.stream().map(p -> new Page(p.getKey(), textGrid(p.getValue(), byKey))).toList();
        String fileBase = safe((head.code() == null ? "" : head.code()) + "-" + head.version() + "-工艺单" + (head.draft() ? "-草稿" : ""));
        return new CraftDoc(head.title(), headLine(head), head.draft(), fileBase, sizes, head.baseSize(), vertical, rows.size(),
                table, pages);
    }

    /** "款号：27CK002　　款式名称：…"：空的项不写（款号、款式名称总写）。导出的再传上来，按这一行认款号 */
    static String headLine(Head h) {
        List<String> parts = new ArrayList<>();
        parts.add("款号：" + blank(h.code()));
        parts.add("款式名称：" + blank(h.name()));
        add(parts, "简称", h.aliasName());
        add(parts, "样衣编号", h.sampleNo());
        add(parts, "版本", h.version());
        add(parts, "尺码组", h.sizeGroup());
        add(parts, "基码", h.baseSize());
        add(parts, "版师", h.author());
        add(parts, "日期", h.date());
        return String.join("　　", parts);
    }

    private static void add(List<String> parts, String label, String value) {
        if (value != null && !value.isBlank()) {
            parts.add(label + "：" + value);
        }
    }

    // ---------------------------------------------------------------- 尺寸表

    /** 一个部位顺着尺码方向的格子：挨着的数一样合成一格（"/" 一样也合），拆开过的码前面断开 */
    record Run(int from, int to, String text) {
    }

    static List<Run> runs(SizeChartRowVO row, List<String> sizes) {
        List<Object> vals = sizes.stream().map(s -> row.getValues().get(s)).toList();
        List<Run> out = new ArrayList<>();
        for (int i = 0; i < vals.size(); ) {
            int j = i;
            while (vals.get(i) != null && j + 1 < vals.size() && CraftContents.same(vals.get(j + 1), vals.get(i))
                    && !row.getSplits().contains(sizes.get(j + 1))) {
                j++;
            }
            out.add(new Run(i, j, text(vals.get(i))));
            i = j + 1;
        }
        return out;
    }

    private static Grid horizontal(List<String> sizes, String base, List<SizeChartRowVO> rows) {
        int n = sizes.size();
        int cols = n + 3;
        List<Cell> cells = new ArrayList<>();
        List<Float> heights = new ArrayList<>();
        cells.add(new Cell(0, 0, 1, 1, "部位", "head"));
        for (int i = 0; i < n; i++) {
            cells.add(new Cell(0, 1 + i, 1, 1, sizes.get(i), sizes.get(i).equals(base) ? "base" : "head"));
        }
        cells.add(new Cell(0, n + 1, 1, 1, "公差", "head"));
        cells.add(new Cell(0, n + 2, 1, 1, "测量方法", "head"));
        heights.add(24f);
        for (int ri = 0; ri < rows.size(); ri++) {
            SizeChartRowVO row = rows.get(ri);
            int r = ri + 1;
            cells.add(new Cell(r, 0, 1, 1, row.getPart(), "part"));
            for (Run run : runs(row, sizes)) {
                cells.add(new Cell(r, 1 + run.from(), 1, run.to() - run.from() + 1, run.text(), "value"));
            }
            cells.add(new Cell(r, n + 1, 1, 1, tol(row), "tol"));
            cells.add(new Cell(r, n + 2, 1, 1, blank(row.getMethod()), "method"));
            heights.add(20f);
        }
        List<Integer> widths = new ArrayList<>();
        widths.add(12);
        sizes.forEach(s -> widths.add(8));
        widths.add(8);
        widths.add(26);
        return new Grid(rows.size() + 1, cols, 1, cells, widths, heights);
    }

    private static Grid vertical(List<String> sizes, String base, List<SizeChartRowVO> rows) {
        int p = rows.size();
        List<Cell> cells = new ArrayList<>();
        List<Float> heights = new ArrayList<>();
        cells.add(new Cell(0, 0, 1, 1, "尺码", "head"));
        for (int ri = 0; ri < p; ri++) {
            cells.add(new Cell(0, 1 + ri, 1, 1, rows.get(ri).getPart(), "head"));
        }
        heights.add(28f);
        for (int si = 0; si < sizes.size(); si++) {
            cells.add(new Cell(1 + si, 0, 1, 1, sizes.get(si), sizes.get(si).equals(base) ? "base" : "head"));
            heights.add(19f);
        }
        for (int ri = 0; ri < p; ri++) {
            for (Run run : runs(rows.get(ri), sizes)) {
                cells.add(new Cell(1 + run.from(), 1 + ri, run.to() - run.from() + 1, 1, run.text(), "value"));
            }
        }
        int tr = 1 + sizes.size();
        cells.add(new Cell(tr, 0, 1, 1, "公差", "head"));
        cells.add(new Cell(tr + 1, 0, 1, 1, "测量方法", "head"));
        for (int ri = 0; ri < p; ri++) {
            cells.add(new Cell(tr, 1 + ri, 1, 1, tol(rows.get(ri)), "tol"));
            cells.add(new Cell(tr + 1, 1 + ri, 1, 1, blank(rows.get(ri).getMethod()), "method"));
        }
        heights.add(20f);
        heights.add(44f);
        List<Integer> widths = new ArrayList<>();
        widths.add(12);
        rows.forEach(r -> widths.add(10));
        return new Grid(tr + 2, p + 1, 1, cells, widths, heights);
    }

    // ---------------------------------------------------------------- 文字页

    private static Grid textGrid(List<Map.Entry<String, List<String>>> groups, Map<String, String> texts) {
        List<Cell> cells = new ArrayList<>();
        List<Float> heights = new ArrayList<>();
        int r = 0;
        for (Map.Entry<String, List<String>> g : groups) {
            List<String> keys = g.getValue();
            boolean single = keys.size() == 1 && label(keys.getFirst()).equals(g.getKey());
            int g0 = r;
            for (String key : keys) {
                String text = texts.getOrDefault(key, "");
                if (!single) {
                    cells.add(new Cell(r, 1, 1, 1, label(key), "label"));
                }
                cells.add(new Cell(r, 2, 1, TEXT_COLS - 2, text, "text"));
                int lines = text.isEmpty() ? 0 : text.lines().mapToInt(l -> Math.max(1, (int) Math.ceil(l.length() / 55.0))).sum();
                heights.add((float) Math.max(PACK.equals(key) ? 22 : 40, lines * 15 + 8));
                r++;
            }
            cells.add(new Cell(g0, 0, r - g0, single ? 2 : 1, g.getKey(), "group"));
        }
        List<Integer> widths = new ArrayList<>();
        widths.add(9);
        for (int c = 1; c < TEXT_COLS; c++) {
            widths.add(12);
        }
        return new Grid(r, TEXT_COLS, 0, cells, widths, heights);
    }

    static String label(String key) {
        return PACK.equals(key) ? "包装方式" : CraftSection.valueOf(key).getLabel();
    }

    // ---------------------------------------------------------------- 小工具

    /** 公差一格："±1"，上下不一样"+1/-0.5"；没写是空 */
    static String tol(SizeChartRowVO row) {
        BigDecimal plus = row.getTolPlus();
        BigDecimal minus = row.getTolMinus();
        if (plus == null && minus == null) {
            return "";
        }
        plus = plus == null ? BigDecimal.ZERO : plus;
        minus = minus == null ? BigDecimal.ZERO : minus;
        return plus.compareTo(minus) == 0 ? "±" + CraftSheetReader.plain(plus)
                : "+" + CraftSheetReader.plain(plus) + "/-" + CraftSheetReader.plain(minus);
    }

    static String text(Object v) {
        if (v == null) {
            return "";
        }
        return v instanceof BigDecimal d ? CraftSheetReader.plain(d) : v.toString();
    }

    private static String blank(String s) {
        return s == null ? "" : s;
    }

    /** 文件名里不能有的字符换成下划线 */
    static String safe(String name) {
        return name.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_");
    }

    /** 尺寸表一个部位都没有：导出时不画表，写一句"尺寸表没填" */
    boolean emptyTable() {
        return partCount == 0;
    }

    /** 文件名：款号-V2-工艺单(-草稿).xlsx */
    String fileName(String ext) {
        return fileBase + "." + ext;
    }
}
