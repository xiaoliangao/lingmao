package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.module.basic.dto.SizeGroupVO;
import com.lingmao.scm.module.basic.service.SizeGroupService;
import com.lingmao.scm.module.system.dto.DictOption;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.module.techpack.dto.CraftImportVO;
import com.lingmao.scm.module.techpack.dto.CraftImportVO.Note;
import com.lingmao.scm.module.techpack.dto.CraftStandardFromExcelVO;
import com.lingmao.scm.module.techpack.dto.CraftTextForm;
import com.lingmao.scm.module.techpack.dto.CraftTextVO;
import com.lingmao.scm.module.techpack.entity.CraftSection;
import com.lingmao.scm.module.techpack.service.impl.CraftContents.Standard;
import com.lingmao.scm.module.techpack.service.impl.CraftSheetReader.Part;
import com.lingmao.scm.module.techpack.service.impl.CraftSheetReader.Result;
import com.lingmao.scm.module.techpack.service.impl.CraftSheetReader.Table;
import com.lingmao.scm.module.techpack.service.impl.CraftSheetReader.Text;
import com.lingmao.scm.module.techpack.service.impl.CraftSheetReader.Value;
import com.lingmao.scm.security.LoginUser;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.Workbook;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 上传的工艺单 Excel → 页面上的草稿（RFC 033 §4.2、§3.1、§3.5，docs/api/01 §3.17.2）：只解析、不写库。
 * 表里写了什么由 CraftSheetReader 读；这里挑用哪张表、去掉不导的行、号型同身高沿用上一码、认尺码组、和公司标准比，
 * 再把"认出来的"那一栏拼成中文句子（页面照顺序显示，不自己拼）
 */
@Component
@RequiredArgsConstructor
public class CraftImporter {

    static final String STYLE_EDIT = "style:style:edit";
    static final String STYLE_REMOVE = "style:style:remove";
    static final String BASICS_ADD = "basic:basics:add";

    private final SizeGroupService sizeGroupService;
    private final DictDataService dictDataService;

    /** 这一款：款号、尺码组（id、码），认尺码组、提醒款号对不对得上用 */
    record Target(String styleCode, Long sizeGroupId, List<String> sizes) {
    }

    CraftImportVO parse(Workbook workbook, String fileName, Integer table, Target target, Standard standard) {
        List<DictOption> packing = dictDataService.listByType(CraftContents.PACKING_DICT);
        Result read = CraftSheetReader.read(workbook, packing.stream().map(DictOption::label).toList());
        CraftImportVO vo = new CraftImportVO();
        vo.setFileName(fileName);
        List<Table> all = read.tables();
        for (int i = 0; i < all.size(); i++) {
            CraftImportVO.Table t = new CraftImportVO.Table();
            t.setIndex(i);
            t.setWhere("「" + all.get(i).sheet() + "」" + all.get(i).place());
            t.setCode(CraftSheetReader.styleInfo(fileName, workbook, all.get(i))[0]);
            vo.getTables().add(t);
        }
        int pick = table == null ? 0 : table;
        Table best = pick >= 0 && pick < all.size() ? all.get(pick) : null;
        String[] info = CraftSheetReader.styleInfo(fileName, workbook, best);
        vo.setCode(info[0]);
        vo.setName(info[1]);
        List<Note> notes = vo.getNotes();
        if (best == null) {
            notes.add(new Note("warn", all.isEmpty()
                    ? "没认出尺寸表：没找到一排尺码（S、M、L、2XL 或 165/76 这样的，一排里要有至少 3 个、不重复）。可以在下面手加部位，或者换一份文件"
                    : "文件里只有 " + all.size() + " 张像尺寸表的，没有第 " + (pick + 1) + " 张"));
        } else {
            vo.setTable(pick);
            vo.setDirection(best.vertical() ? "V" : "H");
            notes.add(new Note("ok", "尺寸表在「" + best.sheet() + "」这一页：" + best.where()));
            for (int i = 0; i < all.size(); i++) {
                if (i != pick) {
                    notes.add(new Note("info", "还有一张：" + vo.getTables().get(i).getWhere()
                            + (vo.getTables().get(i).getCode() == null ? "" : "（" + vo.getTables().get(i).getCode() + "）")
                            + "。默认用页上第一张"));
                }
            }
            sizeChart(vo, best, target, notes);
        }
        if (vo.getCode() != null && target.styleCode() != null && !vo.getCode().equalsIgnoreCase(target.styleCode())) {
            notes.add(new Note("warn", "这份像是另一款的工艺单：表里的款号是 " + vo.getCode() + "，这一款是 " + target.styleCode()));
        }
        texts(vo, read, standard, packing);
        return vo;
    }

    /** 公司标准"从工艺单 Excel 取"：只认有标准的那几段的文字，不认尺寸表 */
    CraftStandardFromExcelVO standardTexts(Workbook workbook) {
        Result read = CraftSheetReader.read(workbook, List.of());
        CraftStandardFromExcelVO vo = new CraftStandardFromExcelVO();
        List<String> missing = new ArrayList<>();
        Map<String, List<String>> bySheet = new LinkedHashMap<>();
        for (CraftSection section : CraftSection.values()) {
            if (!section.hasStandard()) {
                continue;
            }
            Text t = read.texts().get(section);
            if (t == null || t.content().isBlank()) {
                missing.add(section.getLabel());
                continue;
            }
            CraftTextForm f = new CraftTextForm();
            f.setSection(section.name());
            f.setContent(CraftContents.normText(t.content()));
            vo.getTexts().add(f);
            bySheet.computeIfAbsent(t.where().replaceFirst("第 \\d+ 行$", "").strip(), k -> new ArrayList<>()).add(section.getLabel());
        }
        bySheet.forEach((sheet, labels) -> vo.getNotes().add(new Note("ok", sheet + "：" + String.join("、", labels))));
        if (vo.getTexts().isEmpty()) {
            vo.getNotes().add(new Note("warn", "没认出工艺说明：没找到\"裁剪要求\"\"缝制要求\"这些段名"));
        } else if (!missing.isEmpty()) {
            vo.getNotes().add(new Note("info", "没找到：" + String.join("、", missing) + "，在下面填"));
        }
        return vo;
    }

    // ---------------------------------------------------------------- 尺寸表

    private void sizeChart(CraftImportVO vo, Table best, Target target, List<Note> notes) {
        List<String> header = best.sizes();
        List<Part> kept = new ArrayList<>();
        List<String> emptyParts = new ArrayList<>();
        List<String> noName = new ArrayList<>();
        for (Part p : best.parts()) {
            boolean hasValue = !p.values().isEmpty();
            if (p.name().isEmpty()) {
                if (hasValue || p.tol() != null) {
                    noName.add(hasValue ? p.where() : p.where() + "（只有公差 " + p.tol().format() + "）");
                }
                continue;
            }
            if (!hasValue && p.tol() == null && p.method().isEmpty()) {
                emptyParts.add(p.name());
                continue;
            }
            kept.add(p);
        }
        List<Map<String, Value>> cells = kept.stream().map(p -> (Map<String, Value>) new LinkedHashMap<>(p.values())).toList();
        int filledCells = fillSameHeight(header, cells);

        // 尺码组：表里有数的码都在款式的尺码组里就对得上；不然在启用的尺码组里找装得下的
        Map<String, String> styleSpelling = new HashMap<>();
        target.sizes().forEach(s -> styleSpelling.putIfAbsent(CraftSheetReader.normSize(s), s));
        List<String> filled = header.stream().filter(s -> cells.stream().anyMatch(c -> c.containsKey(s) && c.get(s).value() != null)).toList();
        CraftImportVO.SizeGroupMatch group = matchGroup(header, filled, styleSpelling, target, best.baseSize());
        vo.setSizeGroup(group);

        int merged = 0;
        List<String> bad = new ArrayList<>();
        List<String> badTol = new ArrayList<>();
        for (int i = 0; i < kept.size(); i++) {
            Part p = kept.get(i);
            CraftImportVO.Row row = new CraftImportVO.Row();
            row.setPart(cleanPart(p.name()));
            row.setMethod(p.method().isBlank() ? null : p.method().strip());
            row.setTolText(p.tolText());
            if (p.tol() != null && p.tol().bad() == null) {
                row.setTolPlus(p.tol().plus());
                row.setTolMinus(p.tol().minus());
            } else if (p.tol() != null) {
                row.setTolBad(true);
                badTol.add(row.getPart() + "「" + p.tol().bad() + "」");
            }
            for (Map.Entry<String, Value> e : cells.get(i).entrySet()) {
                String key = styleSpelling.getOrDefault(e.getKey(), e.getKey());
                Value v = e.getValue();
                if (v.bad() != null) {
                    row.getBad().put(key, v.bad());
                    bad.add(row.getPart() + " " + key + "「" + v.bad() + "」");
                    continue;
                }
                if (v.value() instanceof BigDecimal d && (d.signum() <= 0 || d.compareTo(new BigDecimal("1000")) >= 0)) {
                    row.getBad().put(key, CraftSheetReader.plain(d));
                    bad.add(row.getPart() + " " + key + "「" + CraftSheetReader.plain(d) + "」");
                    continue;
                }
                row.getValues().put(key, v.value());
                if (v.merged()) {
                    row.getMerged().add(key);
                    merged++;
                }
                if (v.filled()) {
                    row.getFilled().add(key);
                }
            }
            vo.getSizeChart().add(row);
        }
        notes.add(new Note("ok", kept.size() + " 个部位，表里 " + header.size() + " 个码：" + String.join("、", group.getSizes())));
        if (merged > 0) {
            notes.add(new Note("info", merged + " 格是合并单元格读出来的（一样的数合成了一格，按每个码都是这个数）"));
        }
        if (filledCells > 0) {
            notes.add(new Note("info", filledCells + " 格沿用了上一码（同身高的号型只在第一行写了数）"));
        }
        if (!emptyParts.isEmpty()) {
            notes.add(new Note("info", "空着的部位没导：" + String.join("、", emptyParts)));
        }
        if (!noName.isEmpty()) {
            notes.add(new Note("warn", "没有部位名的没导：" + String.join("、", noName)));
        }
        if (!bad.isEmpty()) {
            notes.add(new Note("warn", "不是数字的格子没导：" + String.join("；", bad)));
        }
        if (!badTol.isEmpty()) {
            notes.add(new Note("warn", "公差读不出来：" + String.join("；", badTol) + "，在下面改"));
        }
        notes.add(groupNote(group, header, target));
    }

    /**
     * 号型同身高、只在第一行写了数的（RFC 033 §3.5）：空格的上一个码身高一样、有数，就沿用它。
     * 这个码整列一个数都没有的不补（不做这个码）；字母码不补（更像漏填）。返回补了几格
     */
    static int fillSameHeight(List<String> sizes, List<Map<String, Value>> rows) {
        List<String> columnsWithData = sizes.stream().filter(s -> rows.stream().anyMatch(r -> r.containsKey(s))).toList();
        int n = 0;
        for (Map<String, Value> row : rows) {
            for (int i = 1; i < sizes.size(); i++) {
                String size = sizes.get(i);
                String prev = sizes.get(i - 1);
                String h = CraftSheetReader.height(size);
                if (h == null || row.containsKey(size) || !columnsWithData.contains(size) || !h.equals(CraftSheetReader.height(prev))) {
                    continue;
                }
                Value p = row.get(prev);
                if (p != null && p.value() instanceof BigDecimal) {
                    row.put(size, new Value(p.value(), null, false, true));
                    n++;
                }
            }
        }
        // 按尺码的顺序放回去（补的格子插在后面了）
        for (Map<String, Value> row : rows) {
            Map<String, Value> sorted = new LinkedHashMap<>();
            sizes.stream().filter(row::containsKey).forEach(s -> sorted.put(s, row.get(s)));
            row.clear();
            row.putAll(sorted);
        }
        return n;
    }

    private CraftImportVO.SizeGroupMatch matchGroup(List<String> header, List<String> filled, Map<String, String> styleSpelling,
                                                    Target target, String markedBase) {
        CraftImportVO.SizeGroupMatch m = new CraftImportVO.SizeGroupMatch();
        header.forEach(s -> m.getSizes().add(styleSpelling.getOrDefault(s, s)));
        filled.stream().filter(s -> !styleSpelling.containsKey(s)).forEach(m.getExtra()::add);
        m.setBaseSize(markedBase != null ? styleSpelling.getOrDefault(markedBase, markedBase) : m.getSizes().get((m.getSizes().size() - 1) / 2));
        if (m.getExtra().isEmpty()) {
            m.setStatus("MATCH");
            return m;
        }
        SizeGroupVO found = bestGroup(sizeGroupService.options(), header, filled, target.sizeGroupId());
        if (found != null) {
            m.setStatus("OTHER_GROUP");
            m.setGroupId(found.id());
            m.setGroupName(found.name());
            m.setCanSwitch(LoginUser.hasAuthority(STYLE_EDIT) && LoginUser.hasAuthority(STYLE_REMOVE));
        } else {
            m.setStatus("NO_GROUP");
            m.setCanCreate(LoginUser.hasAuthority(BASICS_ADD));
        }
        return m;
    }

    /** 包含表里全部码的尺码组：码一模一样的优先，其次多出来的码最少的；先按表头的码找，找不到按有数的码找（RFC 033 §3.1） */
    static SizeGroupVO bestGroup(List<SizeGroupVO> groups, List<String> header, List<String> filled, Long exclude) {
        for (List<String> want : List.of(header, filled)) {
            if (want.isEmpty()) {
                continue;
            }
            List<SizeGroupVO> fit = groups.stream().filter(g -> !Objects.equals(g.id(), exclude))
                    .filter(g -> g.sizes().stream().map(CraftSheetReader::normSize).toList().containsAll(want))
                    .sorted(Comparator.comparingInt((SizeGroupVO g) -> g.sizes().size()).thenComparing(SizeGroupVO::id)).toList();
            if (!fit.isEmpty()) {
                return fit.stream().filter(g -> g.sizes().size() == want.size()).findFirst().orElse(fit.getFirst());
            }
        }
        return null;
    }

    private Note groupNote(CraftImportVO.SizeGroupMatch m, List<String> header, Target target) {
        String current = target.sizeGroupId() == null ? null : sizeGroupService.getById(target.sizeGroupId()).name();
        String range = m.getSizes().size() + " 个码（" + m.getSizes().getFirst() + "–" + m.getSizes().getLast() + "）";
        return switch (m.getStatus()) {
            case "MATCH" -> {
                List<String> missing = target.sizes().stream()
                        .filter(s -> !header.contains(CraftSheetReader.normSize(s))).toList();
                yield new Note("ok", "尺码组对得上「" + current + "」"
                        + (missing.isEmpty() ? "（码一个不差）" : "（表里没有 " + String.join("、", missing) + "，当作没填）"));
            }
            case "OTHER_GROUP" -> new Note("warn", "表里是 " + range + "，是「" + m.getGroupName() + "」；款式选的是「" + current + "」。"
                    + (m.isCanSwitch() ? "还没下过单的可以把款式换成「" + m.getGroupName() + "」" : "请有权限的人换尺码组")
                    + "；不在尺码组里的 " + String.join("、", m.getExtra()) + " 保存时不存");
            default -> new Note("warn", "系统里没有这组尺码：" + String.join("、", m.getSizes()) + "。"
                    + (m.isCanCreate() ? "可以用这些码建一个尺码组" : "请有权限的人建尺码组")
                    + "；不在尺码组里的 " + String.join("、", m.getExtra()) + " 保存时不存");
        };
    }

    /** 部位名照原样，去掉首尾空白、全角括号改半角、末尾的"(cm)"，最多 32 个字 */
    static String cleanPart(String name) {
        String s = name.replace('（', '(').replace('）', ')').strip()
                .replaceFirst("(?i)\\s*\\(\\s*cm\\s*\\)$", "").strip();
        return s.length() > CraftContents.MAX_PART ? s.substring(0, CraftContents.MAX_PART) : s;
    }

    // ---------------------------------------------------------------- 工艺说明

    private void texts(CraftImportVO vo, Result read, Standard standard, List<DictOption> packing) {
        int n = 0;
        for (CraftSection section : CraftSection.values()) {
            Text t = read.texts().get(section);
            if (t == null) {
                continue;
            }
            String content = CraftContents.normText(t.content());
            boolean same = section.hasStandard() && !content.isEmpty() && content.equals(CraftContents.normText(standard.of(section)));
            vo.getTexts().add(new CraftTextVO(section.name(), content, same));
            if (!content.isEmpty()) {
                n++;
            }
        }
        if (read.packing() != null) {
            vo.setPackingMode(packing.stream().filter(o -> o.label().equals(read.packing())).map(DictOption::value)
                    .findFirst().orElse(null));
        }
        if (n > 0 || vo.getPackingMode() != null) {
            vo.getNotes().add(new Note("ok", "工艺说明认出 " + n + " 段" + (read.packing() == null ? "" : "，包装方式：" + read.packing())));
        } else {
            vo.getNotes().add(new Note("info", "没认出工艺说明（没找到\"裁剪要求\"\"缝制要求\"这些段名）"));
        }
    }
}
