package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.module.techpack.entity.CraftSection;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 从工艺单 Excel 认出尺寸表、工艺说明、包装方式（RFC 033 §4.2、§3.5）：不靠模板，按字和排法认，甲方现在那套和更早的老格式都能读。
 * 规则照能用的演示（12-10，甲方给的 5 份都认对了）搬过来，只读出表里写了什么；认尺码组、和公司标准比、拼"认出来的"那一栏在 CraftImporter。
 * <ul>
 *   <li>找尺寸表：每一页里找"一排挨着的尺码"，至少 3 个、不重复（S–7XL、2XL = XXL 这些，或者"数字/数字"的号型）。一排在一行里是尺码横排，
 *       在一列里是尺码竖排。尺码推荐表那种一排里码有重复的不算</li>
 *   <li>横排：表头左边、下面几行有字的那一列是部位；表头右边找"公差""测量 / 位置 / 量法"两列。往下读，读到"面料用量""尺码推荐"
 *       这种字，或者连着两行全空就停</li>
 *   <li>竖排：尺码上面那一行是部位，往右读到第一个空表头就停（右边并排的另一张表不读）；尺码下面几行里找"公差""测量 / 位置"两行</li>
 *   <li>合并单元格：合并的范围里每个码都是这个数；只认左上角在数据区里的（合到公差行的，只算尺码那几行）</li>
 *   <li>几张表：像尺寸表的（至少 3 个数）都认出来，按页、再按在页上的先后（先上后左）排，默认用第一张</li>
 *   <li>工艺说明：按"裁剪要求""部位工艺细则"这些字找，取右边第一格的字；包装看"平铺""挂装"后面有没有 √</li>
 * </ul>
 * 只读每页前 400 行、80 列（工艺单远小于这个）
 */
final class CraftSheetReader {

    static final int MAX_ROWS = 400;
    static final int MAX_COLS = 80;

    private static final Pattern LETTER = Pattern.compile("^(XXS|XS|S|M|L|XL|[2-9]XL)$");
    private static final Pattern HAOXING = Pattern.compile("^\\d{3}/\\d{2,3}[A-Z]?$");
    private static final Map<String, String> ALIAS = Map.of("XXL", "2XL", "XXXL", "3XL", "XXXXL", "4XL", "XXXXXL", "5XL");
    private static final Pattern STOP = Pattern.compile("面料用量|尺码推荐|主唛|洗唛|款式图|指示图|备注");
    /** 空白：JS 的 \s 认全角空格、不换行空格，Java 默认不认，所以用 Unicode 的 */
    private static final Pattern WS = Pattern.compile("(?U)\\s+");
    private static final Pattern BASE_MARK = Pattern.compile("[(（]?基码[)）]?|\\*");
    private static final Pattern NUMBER = Pattern.compile("^-?\\d+(\\.\\d+)?$");
    private static final Pattern TOL_SAME = Pattern.compile("^(?:±|\\+/?-)?\\s*(\\d+(?:\\.\\d+)?)$");
    private static final Pattern TOL_TWO = Pattern.compile(
            "^([+-])\\s*(\\d+(?:\\.\\d+)?)\\s*(?:[/ ,，]\\s*([+-])\\s*(\\d+(?:\\.\\d+)?))?$");
    private static final Pattern SEASON_TITLE = Pattern.compile("^(\\d{2}\\s*(?:春夏|秋冬|春|夏|秋|冬))\\s*工艺单");
    private static final Pattern CODE_NAME = Pattern.compile("^([A-Za-z]{1,4}\\d{3,}[\\w-]*)\\s*(.*)$");
    private static final Pattern FILE_CODE = Pattern.compile("^([A-Za-z]{1,4}\\d[\\w-]*)\\s*(.*)$");
    /** 导出的工艺单表头那一行："款号：27CK002　　款式名称：…"（RFC 033 §4.1：导出的再传上来按表头认款号） */
    private static final Pattern HEAD_CODE = Pattern.compile("款号[：:]\\s*([A-Za-z0-9][\\w-]*)");
    private static final Pattern HEAD_NAME = Pattern.compile("款式名称[：:]\\s*([^\\s　]+)");
    private static final Pattern MARK = Pattern.compile("[√✓☑✔■]");
    /** 导出的、模板样例的表头那一行里的名（右边一格是值） */
    private static final java.util.Set<String> HEAD_LABELS = java.util.Set.of("款号", "款式名称", "简称", "样衣编号", "版本",
            "尺码组", "基码", "版师", "日期");

    private static final Map<String, CraftSection> LABELS = Arrays.stream(CraftSection.values())
            .collect(Collectors.toMap(CraftSection::getLabel, s -> s));

    private CraftSheetReader() {
    }

    // ---------------------------------------------------------------- 结果

    /** 一格读出来的：value 是数（两位小数）或 "/"；读不出来的 bad 是原样的字。merged = 从合并单元格读的；filled = 沿用上一码补的 */
    record Value(Object value, String bad, boolean merged, boolean filled) {
    }

    /** 公差：上下（正数）；读不出来的 bad 是原样的字、plus minus 是 null */
    record Tol(BigDecimal plus, BigDecimal minus, String bad) {

        String format() {
            if (bad != null) {
                return bad;
            }
            return plus.compareTo(minus) == 0 ? "±" + plain(plus) : "+" + plain(plus) + "/-" + plain(minus);
        }
    }

    /** 读出来的一行部位。values 的键是规整过的码（表里的顺序）；where 是"第 5 行""第 3 列" */
    record Part(String name, Map<String, Value> values, Tol tol, String tolText, String method, String where) {
    }

    /** 文件里一张像尺寸表的表 */
    record Table(String sheet, int sheetIndex, boolean vertical, int line, List<String> sizes, String baseSize,
                 List<Part> parts, String where, String place, int top, int left, int right, int score) {
    }

    /** 认出来的一段工艺说明：从哪一页哪一行读的 */
    record Text(String content, String where) {
    }

    /** 整份文件认出来的：tables 全部像尺寸表的；texts 认出来的段；packing 打了 √ 的包装方式（原样的字） */
    record Result(List<Table> tables, Map<CraftSection, Text> texts, String packing, List<String> sheetNames) {
    }

    // ---------------------------------------------------------------- 入口

    /** packingLabels：字典里包装方式的名字（平铺、挂装……），看后面有没有 √ */
    static Result read(Workbook workbook, List<String> packingLabels) {
        List<Grid> grids = new ArrayList<>();
        for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
            Grid g = Grid.of(workbook.getSheetAt(i), i);
            if (g != null) {
                grids.add(g);
            }
        }
        List<Table> tables = new ArrayList<>();
        for (Grid g : grids) {
            for (Header h : headers(g)) {
                Table t = h.vertical ? buildV(g, h) : buildH(g, h);
                if (t != null && t.score() >= 3) {
                    tables.add(t);
                }
            }
        }
        tables.sort(Comparator.comparingInt(Table::sheetIndex).thenComparingInt(Table::top).thenComparingInt(Table::left));
        List<String> names = new ArrayList<>();
        for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
            names.add(workbook.getSheetName(i));
        }
        Map<CraftSection, Text> texts = new EnumMap<>(CraftSection.class);
        String packing = texts(grids, texts, packingLabels);
        return new Result(tables, texts, packing, names);
    }

    /**
     * 表上方的款号、款式名称（RFC 033 §4.2）：看表上方、表那几列里的标题格（"27春夏工艺单"跳过，"TS101 测试短袖"拆成款号、款名；
     * 导出的工艺单表头"款号：…　款式名称：…"），没有就看文件名
     */
    static String[] styleInfo(String fileName, Workbook workbook, Table t) {
        String base = (fileName == null ? "" : fileName).replaceFirst("(?i)\\.(xlsx?|xlsm)$", "")
                .replaceFirst("\\s*工艺单.*$", "").strip()
                .replaceFirst("-V\\d+-?$", "");
        Matcher fm = FILE_CODE.matcher(base);
        boolean fileHasCode = fm.matches();
        String code = "";
        String name = "";
        if (t != null) {
            Grid g = Grid.of(workbook.getSheetAt(t.sheetIndex()), t.sheetIndex());
            for (int r = 0; g != null && r < Math.min(t.top(), 6); r++) {
                for (int c = t.left(); c <= t.right(); c++) {
                    String x = clean(text(g.at(r, c)));
                    if (x.isEmpty()) {
                        continue;
                    }
                    Matcher hc = HEAD_CODE.matcher(x);
                    if (hc.find() && code.isEmpty()) {
                        code = hc.group(1).toUpperCase(Locale.ROOT);
                        Matcher hn = HEAD_NAME.matcher(x);
                        if (hn.find()) {
                            name = hn.group(1);
                        }
                        continue;
                    }
                    if (x.equals("款号") || x.equals("款式名称")) {
                        // 表头一格写名、右边一格写值（RFC 033 的模板样例）
                        String value = null;
                        for (int k = c + 1; k <= c + 3 && value == null; k++) {
                            String v = clean(text(g.at(r, k)));
                            value = v.isEmpty() || HEAD_LABELS.contains(v) ? null : v;
                        }
                        if (value != null && x.equals("款号") && code.isEmpty()) {
                            code = value.toUpperCase(Locale.ROOT);
                        } else if (value != null && x.equals("款式名称")) {
                            name = value;
                        }
                        continue;
                    }
                    if (HEAD_LABELS.contains(x) || SEASON_TITLE.matcher(x).find()) {
                        continue;
                    }
                    if (x.contains("：") || x.contains(":") || x.matches("^(尺寸表|尺寸标准指示|款式图|部位).*")
                            || !code.isEmpty() || !name.isEmpty()) {
                        continue;
                    }
                    Matcher cm = CODE_NAME.matcher(x);
                    if (cm.matches()) {
                        code = cm.group(1).toUpperCase(Locale.ROOT);
                        name = cm.group(2).replaceFirst("\\s*工艺单.*$", "").strip();
                    } else {
                        name = x;
                    }
                }
            }
        }
        if (code.isEmpty() && fileHasCode) {
            code = fm.group(1).toUpperCase(Locale.ROOT);
        }
        if (name.isEmpty()) {
            name = fileHasCode ? fm.group(2).strip() : base;
        }
        return new String[]{code.isEmpty() ? null : code, name.isEmpty() ? null : name};
    }

    // ---------------------------------------------------------------- 尺码、数、公差

    /** 规整一个码：全角半角、空白、大小写、"／"；XXL = 2XL、XXXL = 3XL……；去掉"基码"的标记 */
    static String normSize(Object v) {
        if (v == null) {
            return "";
        }
        String s = nfkc(v instanceof BigDecimal d ? plain(d) : v.toString());
        s = BASE_MARK.matcher(WS.matcher(s).replaceAll("")).replaceAll("").toUpperCase(Locale.ROOT);
        return ALIAS.getOrDefault(s, s);
    }

    static boolean isSize(Object v) {
        if (!(v instanceof String)) {
            return false;
        }
        String s = normSize(v);
        return LETTER.matcher(s).matches() || HAOXING.matcher(s).matches();
    }

    /** 号型（170/88A）；字母码不是 */
    static boolean isHaoxing(String size) {
        return HAOXING.matcher(size).matches();
    }

    /** 号型的身高（"/" 前面的数）；不是号型是 null */
    static String height(String size) {
        return isHaoxing(size) ? size.substring(0, size.indexOf('/')) : null;
    }

    /** 一格的数：数字格留两位小数（去掉公式的尾巴）；字"/""-""—"算这个码没有这个部位；"46.5cm" 认；别的字 bad */
    static Value num(Object x, boolean merged) {
        if (x == null) {
            return null;
        }
        if (x instanceof BigDecimal d) {
            return new Value(round2(d), null, merged, false);
        }
        String raw = x.toString();
        String s = WS.matcher(nfkc(raw)).replaceAll("").replaceFirst("(?i)cm$", "");
        if (s.equals("/") || s.equals("-") || s.equals("—")) {
            return new Value("/", null, merged, false);
        }
        if (NUMBER.matcher(s).matches()) {
            return new Value(round2(new BigDecimal(s)), null, merged, false);
        }
        return new Value(null, raw, merged, false);
    }

    /** 公差一格：1 / ±1 上下一样；+1/-0.5、-0.5/+1、+1 -0.5 上下不一样；只写 +1 是只有往上、往下 0。空的是 null；超过 99.99 的算读不出来 */
    static Tol parseTol(Object x) {
        if (x == null || (x instanceof String s && s.isBlank())) {
            return null;
        }
        Tol tol = x instanceof BigDecimal d ? new Tol(round2(d.abs()), round2(d.abs()), null) : parseTolText(x.toString());
        if (tol.bad() == null && (tol.plus().compareTo(new BigDecimal("99.99")) > 0 || tol.minus().compareTo(new BigDecimal("99.99")) > 0)) {
            return new Tol(null, null, tolText(x));
        }
        return tol;
    }

    private static Tol parseTolText(String raw) {
        String s = WS.matcher(nfkc(raw).replace('−', '-').replaceAll("(?i)cm", "")).replaceAll(" ").strip();
        Matcher m = TOL_SAME.matcher(s);
        if (m.matches()) {
            BigDecimal v = round2(new BigDecimal(m.group(1)));
            return new Tol(v, v, null);
        }
        m = TOL_TWO.matcher(s);
        if (m.matches()) {
            BigDecimal plus = BigDecimal.ZERO;
            BigDecimal minus = BigDecimal.ZERO;
            BigDecimal first = round2(new BigDecimal(m.group(2)));
            if (m.group(1).equals("+")) {
                plus = first;
            } else {
                minus = first;
            }
            if (m.group(3) != null) {
                BigDecimal second = round2(new BigDecimal(m.group(4)));
                if (m.group(3).equals("+")) {
                    plus = second;
                } else {
                    minus = second;
                }
            }
            return new Tol(plus, minus, null);
        }
        return new Tol(null, null, raw);
    }

    static String tolText(Object x) {
        return x == null ? null : x instanceof BigDecimal d ? plain(d) : x.toString();
    }

    static BigDecimal round2(BigDecimal v) {
        BigDecimal r = v.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
        return r.scale() < 0 ? r.setScale(0) : r;
    }

    /** 不用科学计数法的写法：100 不写成 1E+2 */
    static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    // ---------------------------------------------------------------- 找表头、读表

    /** 一排挨着的尺码：vertical = 在一列里；line 是那一行（列）；a、b 是起止（含） */
    private record Header(boolean vertical, int line, int a, int b, List<String> sizes, String baseSize) {
    }

    /** 一排挨着的尺码（至少 3 个、不重复）就是表头候选。尺码推荐表那种一排里有重复的码，不算 */
    private static List<Header> headers(Grid g) {
        List<Header> out = new ArrayList<>();
        for (int r = 0; r < g.rows; r++) {
            for (int c = 0; c < g.cols; ) {
                if (!isSize(g.at(r, c))) {
                    c++;
                    continue;
                }
                int s = c;
                while (c < g.cols && isSize(g.at(r, c))) {
                    c++;
                }
                push(g, out, false, r, s, c - 1);
            }
        }
        for (int c = 0; c < g.cols; c++) {
            for (int r = 0; r < g.rows; ) {
                if (!isSize(g.at(r, c))) {
                    r++;
                    continue;
                }
                int s = r;
                while (r < g.rows && isSize(g.at(r, c))) {
                    r++;
                }
                push(g, out, true, c, s, r - 1);
            }
        }
        return out;
    }

    private static void push(Grid g, List<Header> out, boolean vertical, int line, int a, int b) {
        if (b - a + 1 < 3) {
            return;
        }
        List<String> sizes = new ArrayList<>();
        String base = null;
        for (int k = a; k <= b; k++) {
            Object raw = vertical ? g.at(k, line) : g.at(line, k);
            String size = normSize(raw);
            sizes.add(size);
            // 标了"基码"的码：格子里写着（"L(基码)"），或者紧挨着它的前一格（横排在上面一格，竖排在左边一格）写着
            Object before = vertical ? g.at(k, line - 1) : g.at(line - 1, k);
            if (base == null && (raw.toString().contains("基码") || (before instanceof String t && t.contains("基码")))) {
                base = size;
            }
        }
        if (new HashSet<>(sizes).size() != sizes.size()) {
            return;
        }
        out.add(new Header(vertical, line, a, b, sizes, base));
    }

    /** 尺码横排：一行一个部位 */
    private static Table buildH(Grid g, Header h) {
        int r0 = h.line;
        int labelCol = -1;
        for (int c = h.a - 1; c >= 0 && labelCol < 0; c--) {
            int n = 0;
            for (int r = r0 + 1; r < Math.min(g.rows, r0 + 25); r++) {
                if (text(g.at(r, c)) != null && !isSize(g.at(r, c))) {
                    n++;
                }
            }
            if (n >= 2) {
                labelCol = c;
            }
        }
        if (labelCol < 0) {
            return null;
        }
        int tolCol = -1;
        int methodCol = -1;
        for (int c = h.b + 1; c < Math.min(g.cols, h.b + 8); c++) {
            String t = text(g.at(r0, c));
            t = t == null ? "" : t;
            if (tolCol < 0 && t.contains("公差")) {
                tolCol = c;
            } else if (methodCol < 0 && isMethodLabel(t)) {
                methodCol = c;
            }
        }
        BiPredicate<Integer, Integer> inside = (rr, cc) -> rr > r0 && cc >= h.a && cc <= h.b;
        List<Part> parts = new ArrayList<>();
        int blank = 0;
        for (int r = r0 + 1; r < g.rows; r++) {
            String label = clean(text(g.at(r, labelCol)));
            if (!label.isEmpty() && STOP.matcher(label).find()) {
                break;
            }
            List<Object[]> cells = new ArrayList<>();
            for (int i = 0; i < h.sizes.size(); i++) {
                cells.add(g.cellIn(r, h.a + i, inside));
            }
            Object tol = tolCol >= 0 ? g.at(r, tolCol) : null;
            String method = methodCol >= 0 ? text(g.at(r, methodCol)) : null;
            if (label.isEmpty() && cells.stream().allMatch(x -> x[0] == null) && tol == null && method == null) {
                if (++blank >= 2) {
                    break;
                }
                continue;
            }
            blank = 0;
            parts.add(part(label, h.sizes, cells, tol, method, "第 " + (r + 1) + " 行"));
        }
        return table(g, h, parts, "第 " + (r0 + 1) + " 行是尺码，一行一个部位（尺码横排）", "第 " + (r0 + 1) + " 行是尺码（尺码横排）",
                r0, labelCol, Math.max(h.b, Math.max(tolCol, methodCol)));
    }

    /** 尺码竖排：一行一个尺码，一列一个部位，最后是公差、测量方法两行 */
    private static Table buildV(Grid g, Header h) {
        int c0 = h.line;
        int hr = h.a - 1;
        if (hr < 0) {
            return null;
        }
        List<int[]> cols = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int c = c0 + 1; c < g.cols; c++) {
            String t = clean(text(g.at(hr, c)));
            if (t.isEmpty()) {
                break; // 第一个空表头就停：右边并排的另一张表不读
            }
            cols.add(new int[]{c});
            names.add(t);
        }
        int tolRow = -1;
        int methodRow = -1;
        for (int r = h.b + 1; r < Math.min(g.rows, h.b + 6); r++) {
            String t = text(g.at(r, c0));
            t = t == null ? "" : t;
            if (tolRow < 0 && t.contains("公差")) {
                tolRow = r;
            } else if (methodRow < 0 && isMethodLabel(t)) {
                methodRow = r;
            }
        }
        List<Part> parts = new ArrayList<>();
        for (int k = 0; k < cols.size(); k++) {
            int c = cols.get(k)[0];
            List<Object[]> cells = new ArrayList<>();
            for (int i = 0; i < h.sizes.size(); i++) {
                cells.add(g.cellIn(h.a + i, c, (rr, cc) -> rr >= h.a && rr <= h.b && cc == c));
            }
            parts.add(part(names.get(k), h.sizes, cells, tolRow >= 0 ? g.at(tolRow, c) : null,
                    methodRow >= 0 ? text(g.at(methodRow, c)) : null, "第 " + (c + 1) + " 列"));
        }
        return table(g, h, parts, "第 " + (c0 + 1) + " 列是尺码，一行一个尺码（尺码竖排）", "第 " + (c0 + 1) + " 列是尺码（尺码竖排）",
                hr, c0, cols.isEmpty() ? c0 : cols.getLast()[0]);
    }

    private static boolean isMethodLabel(String t) {
        return t.contains("测量") || t.contains("量法") || t.contains("位置");
    }

    private static Table table(Grid g, Header h, List<Part> parts, String where, String place, int top, int left, int right) {
        int score = 0;
        for (Part p : parts) {
            for (Value v : p.values().values()) {
                if (v.value() instanceof BigDecimal) {
                    score++;
                }
            }
        }
        return new Table(g.sheet, g.index, h.vertical, h.line, h.sizes, h.baseSize, parts, where, place, top, left, right, score);
    }

    private static Part part(String name, List<String> sizes, List<Object[]> cells, Object tolRaw, String method, String where) {
        Map<String, Value> values = new LinkedHashMap<>();
        for (int i = 0; i < sizes.size(); i++) {
            Value v = num(cells.get(i)[0], (Boolean) cells.get(i)[1]);
            if (v != null) {
                values.put(sizes.get(i), v);
            }
        }
        return new Part(name, values, parseTol(tolRaw), tolText(tolRaw), method == null ? "" : method.replaceAll("\\n+", ""), where);
    }

    // ---------------------------------------------------------------- 工艺说明

    /** 按段名找，取右边第一格的字（不是另一个段名）；返回打了 √ 的包装方式 */
    private static String texts(List<Grid> grids, Map<CraftSection, Text> found, List<String> packingLabels) {
        Pattern packing = packingLabels.isEmpty() ? null : Pattern.compile("^(" + packingLabels.stream().map(Pattern::quote)
                .collect(Collectors.joining("|")) + ")\\s*([√✓☑✔■])?");
        String mode = null;
        for (Grid g : grids) {
            for (int r = 0; r < g.rows; r++) {
                for (int c = 0; c < g.cols; c++) {
                    String t = clean(text(g.at(r, c)));
                    if (t.isEmpty()) {
                        continue;
                    }
                    CraftSection key = LABELS.get(WS.matcher(t).replaceAll(""));
                    if (key != null && !found.containsKey(key)) {
                        for (int cc = c + 1; cc < g.cols; cc++) {
                            int[] o = g.owner(r, cc);
                            if (o != null && o[0] == r && o[1] == c) {
                                continue;
                            }
                            Object x = g.at(r, cc);
                            if (x == null) {
                                continue;
                            }
                            if (x instanceof String s && !LABELS.containsKey(clean(s))) {
                                found.put(key, new Text(s.replaceFirst("^(?U)\\s+", ""), "「" + g.sheet + "」第 " + (r + 1) + " 行"));
                            }
                            break;
                        }
                    }
                    if (packing != null && mode == null && WS.matcher(t).replaceAll("").equals("包装方式")) {
                        // 导出的工艺单：右边那格写的就是包装方式的名字（不打 √）
                        for (int cc = c + 1; cc < g.cols; cc++) {
                            int[] o = g.owner(r, cc);
                            if (o != null && o[0] == r && o[1] == c) {
                                continue;
                            }
                            String v = clean(text(g.at(r, cc)));
                            if (packingLabels.contains(v)) {
                                mode = v;
                            }
                            break;
                        }
                    }
                    if (packing != null) {
                        Matcher p = packing.matcher(t);
                        if (p.find()) {
                            String next = clean(text(g.at(r, c + 1))) + clean(text(g.at(r, c + 2)));
                            if (p.group(2) != null || MARK.matcher(next).find()) {
                                mode = p.group(1);
                            }
                        }
                    }
                }
            }
        }
        return mode;
    }

    // ---------------------------------------------------------------- 格子

    static String text(Object x) {
        return x instanceof String s ? s : null;
    }

    /** 一格字的规整：连着的空白并成一个空格、去掉末尾的冒号、去掉首尾空白 */
    static String clean(String t) {
        if (t == null) {
            return "";
        }
        return WS.matcher(t).replaceAll(" ").replaceFirst("[：:]\\s*$", "").strip();
    }

    static String nfkc(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFKC);
    }

    /**
     * 一页读成格子：字（去掉 \r、首尾空白，空的当没有）或数（公式取 Excel 存下的结果）；布尔、错误当没有。
     * owner 记合并单元格里除左上角以外的格子归谁（左上角的行列）
     */
    static final class Grid {
        final String sheet;
        final int index;
        final int rows;
        final int cols;
        private final Object[][] v;
        private final Map<Long, int[]> owner = new HashMap<>();

        private Grid(String sheet, int index, int rows, int cols) {
            this.sheet = sheet;
            this.index = index;
            this.rows = rows;
            this.cols = cols;
            this.v = new Object[rows][cols];
        }

        static Grid of(Sheet sheet, int index) {
            int rows = Math.min(sheet.getLastRowNum() + 1, MAX_ROWS);
            int cols = 0;
            for (int r = 0; r < rows; r++) {
                Row row = sheet.getRow(r);
                if (row != null) {
                    cols = Math.max(cols, Math.min(row.getLastCellNum(), MAX_COLS));
                }
            }
            if (rows <= 0 || cols <= 0) {
                return null;
            }
            Grid g = new Grid(sheet.getSheetName(), index, rows, cols);
            for (int r = 0; r < rows; r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                for (int c = 0; c < cols; c++) {
                    g.v[r][c] = value(row.getCell(c));
                }
            }
            for (CellRangeAddress m : sheet.getMergedRegions()) {
                for (int r = m.getFirstRow(); r <= Math.min(m.getLastRow(), rows - 1); r++) {
                    for (int c = m.getFirstColumn(); c <= Math.min(m.getLastColumn(), cols - 1); c++) {
                        if (r != m.getFirstRow() || c != m.getFirstColumn()) {
                            g.owner.put(key(r, c), new int[]{m.getFirstRow(), m.getFirstColumn()});
                        }
                    }
                }
            }
            return g;
        }

        private static Object value(Cell cell) {
            if (cell == null) {
                return null;
            }
            CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
            if (type == CellType.NUMERIC) {
                double d = cell.getNumericCellValue();
                return Double.isFinite(d) ? BigDecimal.valueOf(d) : null;
            }
            if (type == CellType.STRING) {
                String s = cell.getRichStringCellValue().getString().replace("\r", "")
                        .replaceAll("^(?U)\\s+|(?U)\\s+$", "");
                return s.isEmpty() ? null : s;
            }
            return null;
        }

        private static long key(int r, int c) {
            return (long) r * 100_000 + c;
        }

        Object at(int r, int c) {
            return r >= 0 && c >= 0 && r < rows && c < cols ? v[r][c] : null;
        }

        int[] owner(int r, int c) {
            return owner.get(key(r, c));
        }

        /** 一格的值和是不是从合并单元格读的：自己没字、被合并了、合并的左上角在 inside 里，取左上角的 */
        Object[] cellIn(int r, int c, BiPredicate<Integer, Integer> inside) {
            Object own = at(r, c);
            if (own != null) {
                return new Object[]{own, false};
            }
            int[] o = owner(r, c);
            if (o != null && inside.test(o[0], o[1])) {
                Object x = at(o[0], o[1]);
                if (x != null) {
                    return new Object[]{x, true};
                }
            }
            return new Object[]{null, false};
        }
    }
}
