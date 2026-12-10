package com.lingmao.scm.common.excel;

import com.lingmao.scm.common.exception.BizException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 认表（RFC 034 §2.1）：Excel 的一页 + 一个导入的列定义 → 一张"字的表"（表头在第几行、文件里每列对上哪个字段、
 * 每行 Excel 行号 + 字段名 → 字、跳过了哪几行）。10 处导入共用，认出来的表再由 ExcelReader.readTable 逐格解析、校验。
 * <ul>
 *   <li>表头行：前 30 行里对上字段最多的那一行（至少对上 2 个，或者对上了全部必填的；只有一个字段的导入对上 1 个就行）</li>
 *   <li>列怎么对，一步步放宽：规整后一样（ExcelReader.normalizeHeader）→ 别名一样 → 唯一包含（文件里的列名包含字段名或 3 个字以上的别名，
 *       或者反过来，只有一个字段包含得上才算，短的那个至少 2 个字）。一个字段只对一列，靠前的列先对。
 *       认识、但不导入的列（ExcelSchema.ignore、只导出的列）不参与，免得"供应商电话"被包含成"供应商"</li>
 *   <li>两行表头：上一行是横着合并的分组（"价格"盖住"吊牌价""成本价"），下面一行没对上的格子拿"分组 + 这一格"再对一次；
 *       竖着合并、从上一行盖下来的格子（"编码"占两行）算这一行的字</li>
 *   <li>数据行：空行（对上的列都空）跳过；第一个有字的格子是"合计""小计""总计"开头的跳过、记下来；
 *       竖着合并的格子，合并区里每一行都算左上角的值</li>
 *   <li>字：见 ExcelColumn.cellText（数字按显示的字、公式取存下的结果、日期写成 2026-11-05）</li>
 * </ul>
 * 没对上的列、缺了的必填列都不报错：预览里列出来，页面上能挑一列对上或者直接填。
 */
final class ExcelTables {

    /** 表头在前多少行里找 */
    static final int HEADER_ROWS = 30;
    /** 包含着对时，被包含的那个至少几个字 */
    private static final int MIN_CONTAINED = 2;
    /** 别名至少几个字才参与包含着对（两个字的别名只认一模一样的） */
    private static final int MIN_CONTAINED_ALIAS = 3;
    /** 模板里的说明页，不当数据页 */
    private static final Set<String> NOT_DATA = Set.of(Excel.GUIDE_SHEET, Excel.OPTIONS_SHEET);
    private static final List<String> TOTAL_WORDS = List.of("合计", "小计", "总计");

    private ExcelTables() {
    }

    /**
     * 认出来的一页。headerIndex 是 POI 的行下标（从 0 起），没认出表头是 -1；columnOfField 是字段名 → 第几列
     */
    record Recognized(String sourceSheet, int headerIndex, boolean grouped, List<ImportSourceColumn> columns,
                      Map<String, Integer> columnOfField, List<ImportPreviewRow> rows, List<ImportPreviewSheet.Skipped> skipped) {

        static Recognized none(String sourceSheet) {
            return new Recognized(sourceSheet, -1, false, List.of(), Map.of(), List.of(), List.of());
        }

        /** Excel 行号，没认出是 0 */
        int headerRow() {
            return headerIndex + 1;
        }

        boolean found() {
            return headerIndex >= 0;
        }
    }

    /** 能当数据页的：没隐藏、不是模板的说明页、选项页 */
    static List<Sheet> dataSheets(Workbook workbook) {
        List<Sheet> sheets = new ArrayList<>();
        for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
            Sheet sheet = workbook.getSheetAt(i);
            if (!workbook.isSheetHidden(i) && !workbook.isSheetVeryHidden(i) && !NOT_DATA.contains(sheet.getSheetName())) {
                sheets.add(sheet);
            }
        }
        return sheets;
    }

    /**
     * 在 candidates 里挑表头对上字段最多的一页；一样多的，先 preferred 里的名字，再按页的顺序。一页都认不出返回 null。
     * strict：至少对上 2 个字段、而且必填的全对上才算（可有可无的表按列挑页时用，免得随手拿一页不相干的）
     */
    static Sheet bestSheet(Collection<Sheet> candidates, ExcelSchema<?> schema, Collection<String> preferred, boolean strict) {
        Sheet best = null;
        int bestScore = 0;
        boolean bestPreferred = false;
        for (Sheet sheet : candidates) {
            Header header = findHeader(sheet, schema, new Merges(sheet));
            if (header == null || strict && !(header.score() >= 2 && allRequired(header, schema))) {
                continue;
            }
            boolean isPreferred = preferred.contains(sheet.getSheetName());
            if (header.score() > bestScore || header.score() == bestScore && isPreferred && !bestPreferred) {
                best = sheet;
                bestScore = header.score();
                bestPreferred = isPreferred;
            }
        }
        return best;
    }

    /**
     * 认一页。mapping 是页面上指定的 字段名 → 第几列（null = 不导这个字段），盖过自动对的结果。
     * 超过 5000 行抛 1000；sheetName 是问题、提示里说的表名（一张表的导入是 null）
     */
    static Recognized recognize(Sheet sheet, ExcelSchema<?> schema, Map<String, Integer> mapping, String sheetName) {
        Merges merges = new Merges(sheet);
        Header header = findHeader(sheet, schema, merges);
        if (header == null) {
            return Recognized.none(sheet.getSheetName());
        }
        Map<Integer, ExcelColumn<?, ?>> fieldAt = new TreeMap<>(header.fieldAt());
        applyMapping(fieldAt, schema, mapping);

        List<ImportSourceColumn> columns = new ArrayList<>();
        Set<Integer> indexes = new TreeSet<>(fieldAt.keySet());
        header.cells().forEach(cell -> {
            if (!cell.own().isEmpty() || cell.group() != null) {
                indexes.add(cell.index());
            }
        });
        Map<Integer, HeaderCell> cellAt = new HashMap<>();
        header.cells().forEach(cell -> cellAt.put(cell.index(), cell));
        Map<String, Integer> columnOfField = new LinkedHashMap<>();
        for (int index : indexes) {
            HeaderCell cell = cellAt.get(index);
            ExcelColumn<?, ?> field = fieldAt.get(index);
            columns.add(new ImportSourceColumn(index, cell == null ? "" : cell.display(), field == null ? null : field.header()));
            if (field != null) {
                columnOfField.put(field.header(), index);
            }
        }

        DataFormatter formatter = ExcelReader.formatter();
        List<ImportPreviewRow> rows = new ArrayList<>();
        List<ImportPreviewSheet.Skipped> skipped = new ArrayList<>();
        for (int index = header.rowIndex() + 1; index <= sheet.getLastRowNum(); index++) {
            Row row = sheet.getRow(index);
            String first = firstText(row, formatter);
            if (isTotal(first)) {
                skipped.add(new ImportPreviewSheet.Skipped(index + 1, first));
                continue;
            }
            Map<String, String> cells = new LinkedHashMap<>();
            for (Map.Entry<Integer, ExcelColumn<?, ?>> e : fieldAt.entrySet()) {
                String text = e.getValue().cellText(merges.cell(sheet, row, index, e.getKey()), formatter);
                if (!text.isEmpty()) {
                    cells.put(e.getValue().header(), text);
                }
            }
            // 空行跳过：有的人在中间空几行分组，删了数据的行也常常还留着格式
            if (cells.isEmpty()) {
                continue;
            }
            if (rows.size() >= Excel.MAX_IMPORT_ROWS) {
                throw tooManyRows(sheetName);
            }
            rows.add(new ImportPreviewRow(index + 1, cells));
        }
        return new Recognized(sheet.getSheetName(), header.rowIndex(), header.grouped(), List.copyOf(columns),
                columnOfField, List.copyOf(rows), List.copyOf(skipped));
    }

    /** 超过 5000 行：整个文件（整张表）不收 */
    static BizException tooManyRows(String sheetName) {
        String where = sheetName == null ? "" : "「" + sheetName + "」这张表";
        return new BizException(where + "超过 " + Excel.MAX_IMPORT_ROWS + " 行了，请拆成几次分批导入");
    }

    /** 页面上指定的对法：一个字段只对一列，一列只对一个字段；列号不对、字段名不认识的不管 */
    private static void applyMapping(Map<Integer, ExcelColumn<?, ?>> fieldAt, ExcelSchema<?> schema, Map<String, Integer> mapping) {
        if (mapping == null || mapping.isEmpty()) {
            return;
        }
        Map<String, ExcelColumn<?, ?>> byName = new HashMap<>();
        schema.importColumns().forEach(column -> byName.put(column.header(), column));
        mapping.forEach((name, index) -> {
            ExcelColumn<?, ?> column = byName.get(name);
            if (column == null) {
                return;
            }
            fieldAt.values().removeIf(column::equals);
            if (index != null && index >= 0 && index < 16_384) {
                fieldAt.put(index, column);
            }
        });
    }

    // ---------- 表头 ----------

    /**
     * 表头里的一格。own 是这一格的字（竖着合并、从上面盖下来的算上面的字）；group 是上一行横着合并、盖住这一格的分组名
     * （"价格"），没有是 null
     */
    record HeaderCell(int index, String own, String group) {

        String display() {
            if (group == null) {
                return own;
            }
            return own.isEmpty() ? group : group + " / " + own;
        }
    }

    /** 一行当表头时认出来的样子：列号 → 字段 */
    record Header(int rowIndex, List<HeaderCell> cells, Map<Integer, ExcelColumn<?, ?>> fieldAt, boolean grouped) {

        int score() {
            return fieldAt.size();
        }
    }

    /** 前 30 行里对上字段最多、够格的那一行；一样多的取靠上的。都不够格返回 null */
    static Header findHeader(Sheet sheet, ExcelSchema<?> schema, Merges merges) {
        DataFormatter formatter = ExcelReader.formatter();
        Header best = null;
        int last = Math.min(sheet.getLastRowNum(), HEADER_ROWS - 1);
        for (int index = 0; index <= last; index++) {
            List<HeaderCell> cells = headerCells(sheet, index, merges, formatter);
            if (cells.isEmpty()) {
                continue;
            }
            Header header = match(schema, index, cells);
            if (qualifies(header, schema) && (best == null || header.score() > best.score())) {
                best = header;
            }
        }
        return best;
    }

    /** 至少对上 2 个字段（只有一个字段的导入 1 个），或者对上了全部必填的 */
    private static boolean qualifies(Header header, ExcelSchema<?> schema) {
        List<? extends ExcelColumn<?, ?>> fields = schema.importColumns();
        if (header.score() >= Math.min(2, fields.size())) {
            return header.score() > 0;
        }
        return fields.stream().anyMatch(ExcelColumn::isRequired) && allRequired(header, schema);
    }

    private static boolean allRequired(Header header, ExcelSchema<?> schema) {
        return header.fieldAt().values().containsAll(schema.importColumns().stream().filter(ExcelColumn::isRequired).toList());
    }

    /** 整页一个字都没有 */
    static boolean isBlank(Sheet sheet) {
        DataFormatter formatter = ExcelReader.formatter();
        for (Row row : sheet) {
            if (nonEmpty(row, formatter) > 0) {
                return false;
            }
        }
        return true;
    }

    private static List<HeaderCell> headerCells(Sheet sheet, int index, Merges merges, DataFormatter formatter) {
        Row row = sheet.getRow(index);
        Set<Integer> columns = new TreeSet<>();
        if (row != null) {
            for (Cell cell : row) {
                columns.add(cell.getColumnIndex());
            }
        }
        columns.addAll(merges.columnsCovering(index));
        if (columns.isEmpty()) {
            return List.of();
        }
        // 上一行里横着合并、又没盖满整个表头的格子是分组名（盖满的是标题："××供应商资料"）；上一行只有一格字的也是标题
        boolean upperHasGroups = index > 0 && nonEmpty(sheet.getRow(index - 1), formatter) >= 2;
        int width = 0;
        for (int column : columns) {
            if (!ExcelReader.textOf(merges.cell(sheet, row, index, column), formatter).isEmpty()) {
                width++;
            }
        }
        List<HeaderCell> cells = new ArrayList<>();
        for (int column : columns) {
            String own = ExcelReader.textOf(merges.cell(sheet, row, index, column), formatter);
            String group = null;
            CellRangeAddress above = upperHasGroups ? merges.region(index - 1, column) : null;
            if (above != null && above.getLastRow() == index - 1 && above.getNumberOfCells() > 1
                    && above.getLastColumn() > above.getFirstColumn()
                    && above.getLastColumn() - above.getFirstColumn() + 1 < width) {
                Row top = sheet.getRow(above.getFirstRow());
                String text = top == null ? "" : ExcelReader.textOf(top.getCell(above.getFirstColumn()), formatter);
                group = text.isEmpty() || text.equals(own) ? null : text;
            }
            if (!own.isEmpty() || group != null) {
                cells.add(new HeaderCell(column, own, group));
            }
        }
        return cells;
    }

    /** 对列：规整后一样 → 别名一样 → 唯一包含；这一格自己的字都对不上的，再拿"分组 + 这一格"对一遍 */
    private static Header match(ExcelSchema<?> schema, int rowIndex, List<HeaderCell> cells) {
        List<? extends ExcelColumn<?, ?>> fields = schema.importColumns();
        Set<String> known = new HashSet<>();
        schema.columns().stream().filter(column -> !column.importable())
                .forEach(column -> known.add(ExcelReader.normalizeHeader(column.header())));
        Map<Integer, ExcelColumn<?, ?>> fieldAt = new LinkedHashMap<>();
        Set<ExcelColumn<?, ?>> used = new HashSet<>();
        boolean grouped = cells.stream().anyMatch(cell -> cell.group() != null);
        for (boolean combined : new boolean[]{false, true}) {
            for (Step step : Step.values()) {
                for (HeaderCell cell : cells) {
                    if (fieldAt.containsKey(cell.index()) || combined && cell.group() == null) {
                        continue;
                    }
                    String key = ExcelReader.normalizeHeader(combined ? cell.group() + cell.own() : cell.own());
                    if (key.isEmpty() || !combined && (schema.isIgnored(key) || known.contains(key))) {
                        continue;
                    }
                    // 和某个字段的名字、别名一模一样，那个字段又已经对给了前面的列：这是重复的列，不再往别的字段上包含
                    ExcelColumn<?, ?> exact = Step.NAME.find(key, fields, Set.of());
                    if (exact == null) {
                        exact = Step.ALIAS.find(key, fields, Set.of());
                    }
                    if (exact != null && used.contains(exact)) {
                        continue;
                    }
                    ExcelColumn<?, ?> hit = step.find(key, fields, used);
                    if (hit != null) {
                        fieldAt.put(cell.index(), hit);
                        used.add(hit);
                    }
                }
            }
        }
        return new Header(rowIndex, cells, fieldAt, grouped);
    }

    /** 对列的三步 */
    private enum Step {
        NAME, ALIAS, CONTAINS;

        ExcelColumn<?, ?> find(String key, List<? extends ExcelColumn<?, ?>> fields, Set<ExcelColumn<?, ?>> used) {
            ExcelColumn<?, ?> found = null;
            for (ExcelColumn<?, ?> field : fields) {
                if (used.contains(field)) {
                    continue;
                }
                boolean hit = switch (this) {
                    case NAME -> ExcelReader.normalizeHeader(field.header()).equals(key);
                    case ALIAS -> field.aliases().stream().anyMatch(alias -> ExcelReader.normalizeHeader(alias).equals(key));
                    case CONTAINS -> contains(key, ExcelReader.normalizeHeader(field.header()))
                            || field.aliases().stream().map(ExcelReader::normalizeHeader)
                            .anyMatch(alias -> alias.length() >= MIN_CONTAINED_ALIAS && contains(key, alias));
                };
                if (!hit) {
                    continue;
                }
                if (this != CONTAINS) {
                    return field;
                }
                if (found != null) {
                    return null;   // 两个字段都包含得上：说不准是哪个，不对
                }
                found = field;
            }
            return found;
        }

        private static boolean contains(String a, String b) {
            String shorter = a.length() <= b.length() ? a : b;
            String longer = shorter == a ? b : a;
            return shorter.length() >= MIN_CONTAINED && longer.contains(shorter);
        }
    }

    private static int nonEmpty(Row row, DataFormatter formatter) {
        int count = 0;
        if (row != null) {
            for (Cell cell : row) {
                if (!ExcelReader.textOf(cell, formatter).isEmpty()) {
                    count++;
                }
            }
        }
        return count;
    }

    // ---------- 数据行 ----------

    /** 一行里第一个有字的格子（看文件里实际有的格子，合并区盖住的不算） */
    private static String firstText(Row row, DataFormatter formatter) {
        if (row == null) {
            return "";
        }
        for (Cell cell : row) {
            String text = ExcelReader.textOf(cell, formatter);
            if (!text.isEmpty()) {
                return text;
            }
        }
        return "";
    }

    private static boolean isTotal(String text) {
        String plain = text.replaceAll("\\s+", "");
        return TOTAL_WORDS.stream().anyMatch(plain::startsWith);
    }

    /**
     * 一页的合并区。表头那几行（前 31 行）按行列出盖住的格子；数据行只管竖着合并的：
     * 合并区第一列的格子，合并区里每一行都取左上角那一格
     */
    static final class Merges {

        /** 列 → (起始行 → 合并区)：同一列的合并区不重叠，floorEntry 一下就知道某一行在不在里面 */
        private final Map<Integer, NavigableMap<Integer, CellRangeAddress>> byFirstColumn = new HashMap<>();
        /** 表头那几行：行 → 盖住这一行的合并区 */
        private final Map<Integer, List<CellRangeAddress>> headerRows = new HashMap<>();

        Merges(Sheet sheet) {
            for (CellRangeAddress region : sheet.getMergedRegions()) {
                byFirstColumn.computeIfAbsent(region.getFirstColumn(), k -> new TreeMap<>()).put(region.getFirstRow(), region);
                for (int r = Math.max(0, region.getFirstRow()); r <= Math.min(region.getLastRow(), HEADER_ROWS); r++) {
                    headerRows.computeIfAbsent(r, k -> new ArrayList<>()).add(region);
                }
            }
        }

        /** 表头那几行里盖住 (row, column) 的合并区，没有是 null */
        CellRangeAddress region(int row, int column) {
            for (CellRangeAddress region : headerRows.getOrDefault(row, List.of())) {
                if (region.isInRange(row, column)) {
                    return region;
                }
            }
            return null;
        }

        /** 表头那几行里，合并区在这一行盖住的列（格子本身可能不存在） */
        Set<Integer> columnsCovering(int row) {
            Set<Integer> columns = new TreeSet<>();
            for (CellRangeAddress region : headerRows.getOrDefault(row, List.of())) {
                if (region.getFirstRow() < row) {
                    columns.add(region.getFirstColumn());
                }
            }
            return columns;
        }

        /** (rowIndex, column) 这一格；在竖着合并的合并区第一列、又不是左上角的，给左上角那一格 */
        Cell cell(Sheet sheet, Row row, int rowIndex, int column) {
            NavigableMap<Integer, CellRangeAddress> regions = byFirstColumn.get(column);
            if (regions != null) {
                Map.Entry<Integer, CellRangeAddress> entry = regions.floorEntry(rowIndex);
                if (entry != null && entry.getKey() < rowIndex && entry.getValue().getLastRow() >= rowIndex) {
                    Row top = sheet.getRow(entry.getKey());
                    return top == null ? null : top.getCell(column);
                }
            }
            return row == null ? null : row.getCell(column);
        }
    }
}
