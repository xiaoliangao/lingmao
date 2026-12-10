package com.lingmao.scm.module.techpack.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.system.dto.DictOption;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.module.techpack.dto.CraftContentVO;
import com.lingmao.scm.module.techpack.dto.CraftForm;
import com.lingmao.scm.module.techpack.dto.CraftTextForm;
import com.lingmao.scm.module.techpack.dto.CraftTextVO;
import com.lingmao.scm.module.techpack.dto.SizeChartRowForm;
import com.lingmao.scm.module.techpack.dto.SizeChartRowVO;
import com.lingmao.scm.module.techpack.entity.CraftSection;
import com.lingmao.scm.module.techpack.entity.CraftStandardText;
import com.lingmao.scm.module.techpack.entity.CraftText;
import com.lingmao.scm.module.techpack.entity.PackStatus;
import com.lingmao.scm.module.techpack.entity.SizeChartRow;
import com.lingmao.scm.module.techpack.entity.SizeChartValue;
import com.lingmao.scm.module.techpack.entity.TechPack;
import com.lingmao.scm.module.techpack.mapper.CraftStandardMapper;
import com.lingmao.scm.module.techpack.mapper.CraftTextMapper;
import com.lingmao.scm.module.techpack.mapper.SizeChartRowMapper;
import com.lingmao.scm.module.techpack.mapper.SizeChartValueMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 资料包的工艺单内容（RFC 033 §2、§6，docs/api/01 §3.17.1）：尺寸表（tp_size_chart_row / value）、工艺说明（tp_craft_text）、
 * 公司标准（tp_craft_standard）。包装方式在 tp_tech_pack.packing_mode，由 TechPackServiceImpl 随单头改。
 * <ul>
 *   <li>草稿里工艺说明只存本款填的、本款改过的段；用标准的段显示时取现在的公司标准</li>
 *   <li>生效时把用标准的段存进这一版（is_standard = true），以后标准再改，生效过的版本不变</li>
 *   <li>修订、复制成新款只带本款填的、改过的段（新草稿接着用现在的标准）；复制成新款去掉新尺码组里没有的码</li>
 * </ul>
 * 外键不级联：删的时候先删格子再删部位
 */
@Component
@RequiredArgsConstructor
public class CraftContents {

    static final int MAX_ROWS = 60;
    static final int MAX_PART = 32;
    static final int MAX_METHOD = 100;
    static final int MAX_TEXT = 4000;
    static final String NA = "/";
    static final String PACKING_DICT = "packing_mode";
    private static final BigDecimal MAX_VALUE = new BigDecimal("1000");
    private static final BigDecimal MAX_TOL = new BigDecimal("99.99");

    private final SizeChartRowMapper rowMapper;
    private final SizeChartValueMapper valueMapper;
    private final CraftTextMapper textMapper;
    private final CraftStandardMapper standardMapper;
    private final DictDataService dictDataService;

    /** 现在的公司标准：有标准的段 → 字（没设过的段不在里面）；time 是最后改的时间，一段都没设过是 null */
    public record Standard(Map<CraftSection, String> texts, OffsetDateTime time, Long updateBy) {

        String of(CraftSection section) {
            return texts.getOrDefault(section, "");
        }
    }

    /** 校验过、待写库的工艺单 */
    record Validated(List<SizeChartRowVO> rows, List<CraftText> texts, String packingMode) {
    }

    // ---------------------------------------------------------------- 读

    public Standard standard() {
        Map<CraftSection, String> texts = new EnumMap<>(CraftSection.class);
        OffsetDateTime time = null;
        Long by = null;
        for (CraftStandardText t : standardMapper.selectAll()) {
            CraftSection section = CraftSection.of(t.getSection()).orElse(null);
            if (section == null || !section.hasStandard()) {
                continue;
            }
            texts.put(section, t.getContent());
            if (time == null || t.getUpdateTime().isAfter(time)) {
                time = t.getUpdateTime();
                by = t.getUpdateBy();
            }
        }
        return new Standard(texts, time, by);
    }

    /** 存着的尺寸表，按排的顺序；只留 sizes 里的码（草稿是款式现在的尺码组，生效版是快照），按 sizes 的顺序 */
    public List<SizeChartRowVO> rows(long packId, List<String> sizes) {
        List<SizeChartRow> rows = rowMapper.selectList(new LambdaQueryWrapper<SizeChartRow>()
                .eq(SizeChartRow::getTechPackId, packId).orderByAsc(SizeChartRow::getSeq).orderByAsc(SizeChartRow::getId));
        if (rows.isEmpty()) {
            return new ArrayList<>();
        }
        Map<Long, Map<String, SizeChartValue>> cells = new HashMap<>();
        for (SizeChartValue v : valueMapper.selectByRows(rows.stream().map(SizeChartRow::getId).toList())) {
            cells.computeIfAbsent(v.getRowId(), k -> new HashMap<>()).put(v.getSizeCode(), v);
        }
        List<SizeChartRowVO> out = new ArrayList<>();
        for (SizeChartRow row : rows) {
            SizeChartRowVO vo = new SizeChartRowVO();
            vo.setPart(row.getPartName());
            vo.setTolPlus(norm(row.getTolPlus()));
            vo.setTolMinus(norm(row.getTolMinus()));
            vo.setMethod(row.getMeasureMethod());
            Map<String, SizeChartValue> mine = cells.getOrDefault(row.getId(), Map.of());
            for (String size : sizes) {
                SizeChartValue v = mine.get(size);
                if (v == null) {
                    continue;
                }
                vo.getValues().put(size, Boolean.TRUE.equals(v.getNa()) ? NA : norm(v.getValue()));
                if (Boolean.TRUE.equals(v.getSplitBefore())) {
                    vo.getSplits().add(size);
                }
            }
            out.add(vo);
        }
        return out;
    }

    /**
     * 详情、导出里的工艺单。工艺说明 11 段都给：草稿里没存的、有标准的段用现在的标准（standard = true，没设过是 ""）；
     * 生效、作废的版本照存下的给，没存的（V80 以前生效的、本款填的段空着）是 ""、standard = false
     */
    public CraftContentVO view(TechPack pack, List<String> sizes) {
        boolean draft = pack.getStatus() == PackStatus.DRAFT;
        Standard standard = draft ? standard() : null;
        Map<String, CraftText> stored = textMapper.selectByPack(pack.getId()).stream()
                .collect(Collectors.toMap(CraftText::getSection, t -> t, (a, b) -> a));
        List<CraftTextVO> texts = new ArrayList<>();
        for (CraftSection section : CraftSection.values()) {
            CraftText t = stored.get(section.name());
            if (t != null && (!draft || !Boolean.TRUE.equals(t.getStandard()))) {
                texts.add(new CraftTextVO(section.name(), t.getContent(), Boolean.TRUE.equals(t.getStandard())));
            } else if (draft && section.hasStandard()) {
                texts.add(new CraftTextVO(section.name(), standard.of(section), true));
            } else {
                texts.add(new CraftTextVO(section.name(), "", false));
            }
        }
        CraftContentVO vo = new CraftContentVO();
        vo.setSizeChart(rows(pack.getId(), sizes));
        vo.setTexts(texts);
        vo.setPackingMode(pack.getPackingMode());
        vo.setStandardTime(draft ? standard.time() : pack.getCraftStandardTime());
        return vo;
    }

    // ---------------------------------------------------------------- 校验

    /**
     * 保存前查一遍（docs/api/01 §3.17.1），有错 1000 说是哪个部位、哪一段；段名不对、同一段发两次 400。
     * 工艺说明和现在的公司标准一字不差的、空的不存
     */
    Validated validate(CraftForm form, List<String> sizes, Standard standard) {
        List<SizeChartRowForm> input = form.getSizeChart() == null ? List.of() : form.getSizeChart();
        if (input.size() > MAX_ROWS) {
            throw new BizException("尺寸表最多 " + MAX_ROWS + " 个部位，现在有 " + input.size() + " 个");
        }
        Set<String> sizeSet = Set.copyOf(sizes);
        Set<String> extra = new LinkedHashSet<>();
        Set<String> seen = new HashSet<>();
        List<SizeChartRowVO> rows = new ArrayList<>();
        for (int i = 0; i < input.size(); i++) {
            SizeChartRowForm f = input.get(i);
            String part = f.getPart() == null ? "" : f.getPart().strip();
            String at = part.isEmpty() ? "尺寸表第 " + (i + 1) + " 行" : "「" + part + "」";
            if (part.isEmpty()) {
                throw new BizException(at + "要写部位");
            }
            if (part.length() > MAX_PART) {
                throw new BizException(at + "部位名最多 " + MAX_PART + " 个字");
            }
            if (!seen.add(partKey(part))) {
                throw new BizException("尺寸表里" + at + "写了两次，一个部位一行");
            }
            SizeChartRowVO row = new SizeChartRowVO();
            row.setPart(part);
            BigDecimal plus = tol(f.getTolPlus(), at);
            BigDecimal minus = tol(f.getTolMinus(), at);
            if (plus != null || minus != null) {
                row.setTolPlus(plus == null ? BigDecimal.ZERO : plus);
                row.setTolMinus(minus == null ? BigDecimal.ZERO : minus);
            }
            String method = f.getMethod() == null ? null : f.getMethod().strip();
            if (method != null && method.length() > MAX_METHOD) {
                throw new BizException(at + "的测量方法最多 " + MAX_METHOD + " 字");
            }
            row.setMethod(method == null || method.isEmpty() ? null : method);
            Map<String, Object> values = f.getValues() == null ? Map.of() : f.getValues();
            for (String size : sizes) {
                Object raw = values.get(size);
                if (raw != null) {
                    row.getValues().put(size, cell(raw, at, size));
                }
            }
            values.forEach((size, raw) -> {
                if (raw != null && !sizeSet.contains(size)) {
                    extra.add(size);
                }
            });
            if (f.getSplits() != null) {
                sizes.stream().filter(s -> f.getSplits().contains(s) && row.getValues().containsKey(s))
                        .forEach(row.getSplits()::add);
            }
            rows.add(row);
        }
        if (!extra.isEmpty()) {
            throw new BizException("尺寸表里有尺码组没有的码：" + String.join("、", extra));
        }
        return new Validated(rows, texts(form.getTexts(), standard), packing(form.getPackingMode()));
    }

    private List<CraftText> texts(List<CraftTextForm> input, Standard standard) {
        List<CraftText> out = new ArrayList<>();
        Set<CraftSection> seen = new HashSet<>();
        for (CraftTextForm f : input == null ? List.<CraftTextForm>of() : input) {
            CraftSection section = CraftSection.of(f.getSection())
                    .orElseThrow(() -> new BizException(400, "工艺说明没有「" + f.getSection() + "」这一段"));
            if (!seen.add(section)) {
                throw new BizException(400, "工艺说明「" + section.getLabel() + "」发了两次");
            }
            String content = normText(f.getContent());
            if (content.length() > MAX_TEXT) {
                throw new BizException(400, "工艺说明「" + section.getLabel() + "」最多 " + MAX_TEXT + " 字");
            }
            if (content.isEmpty() || (section.hasStandard() && content.equals(normText(standard.of(section))))) {
                continue; // 空的、和公司标准一字不差的：用标准（有标准的段）或不存（本款填的段）
            }
            out.add(new CraftText(null, section.name(), content, false));
        }
        return out;
    }

    private String packing(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        boolean known = dictDataService.listByType(PACKING_DICT).stream().map(DictOption::value).anyMatch(value::equals);
        if (!known) {
            throw new BizException("包装方式「" + value + "」不在字典里，请重新选");
        }
        return value;
    }

    private static Object cell(Object raw, String at, String size) {
        if (raw instanceof String s && NA.equals(s.strip())) {
            return NA;
        }
        BigDecimal v = decimal(raw);
        if (v == null || v.compareTo(BigDecimal.ZERO) <= 0 || v.compareTo(MAX_VALUE) >= 0 || v.stripTrailingZeros().scale() > 2) {
            throw new BizException(at + "的 " + size + " 要写 0 到 1000 之间的数（最多两位小数），没有这个部位写 /");
        }
        return norm(v);
    }

    private static BigDecimal tol(BigDecimal v, String at) {
        if (v == null) {
            return null;
        }
        if (v.signum() < 0 || v.compareTo(MAX_TOL) > 0 || v.stripTrailingZeros().scale() > 2) {
            throw new BizException(at + "的公差要写 0 到 99.99 之间的数，最多两位小数");
        }
        return norm(v);
    }

    private static BigDecimal decimal(Object raw) {
        if (raw instanceof BigDecimal d) {
            return d;
        }
        if (raw instanceof Integer || raw instanceof Long || raw instanceof Short) {
            return BigDecimal.valueOf(((Number) raw).longValue());
        }
        if (raw instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? new BigDecimal(Double.toString(d)) : null;
        }
        if (raw instanceof String s) {
            try {
                return new BigDecimal(s.strip());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /** 部位名比重复用：不分大小写、全角半角、空白 */
    static String partKey(String part) {
        return Normalizer.normalize(part, Normalizer.Form.NFKC).replaceAll("(?U)\\s+", "").toLowerCase(Locale.ROOT);
    }

    /** 工艺说明比对、存库前的写法：换行统一成 \n，去掉首尾空白 */
    static String normText(String s) {
        return s == null ? "" : s.replace("\r\n", "\n").replace('\r', '\n').strip();
    }

    /** 去掉多余的 0：46.50 → 46.5，50.00 → 50（不写成 5E+1） */
    static BigDecimal norm(BigDecimal v) {
        return v == null ? null : CraftSheetReader.round2(v);
    }

    // ---------------------------------------------------------------- 写

    /** 整份覆盖（保存草稿）：先删再写 */
    void replace(long packId, Validated content) {
        clear(packId);
        writeRows(packId, content.rows());
        insertTexts(packId, content.texts());
    }

    /** 删掉一版的尺寸表、工艺说明（删草稿、整份覆盖前） */
    public void clear(long packId) {
        valueMapper.deleteByPack(packId);
        rowMapper.delete(new LambdaQueryWrapper<SizeChartRow>().eq(SizeChartRow::getTechPackId, packId));
        textMapper.deleteByPack(packId);
    }

    /**
     * 修订、复制成新款：尺寸表（数、拆开）和本款填的、改过的段带过去。sizes 不是 null 时只带这些码（复制成新款换了尺码组）
     */
    void copy(long fromPackId, long toPackId, Collection<String> sizes) {
        List<SizeChartRow> rows = rowMapper.selectList(new LambdaQueryWrapper<SizeChartRow>()
                .eq(SizeChartRow::getTechPackId, fromPackId).orderByAsc(SizeChartRow::getSeq).orderByAsc(SizeChartRow::getId));
        if (!rows.isEmpty()) {
            Map<Long, List<SizeChartValue>> cells = valueMapper.selectByRows(rows.stream().map(SizeChartRow::getId).toList())
                    .stream().filter(v -> sizes == null || sizes.contains(v.getSizeCode()))
                    .collect(Collectors.groupingBy(SizeChartValue::getRowId));
            List<SizeChartValue> values = new ArrayList<>();
            for (SizeChartRow row : rows) {
                Long oldId = row.getId();
                row.setId(null);
                row.setTechPackId(toPackId);
                rowMapper.insert(row);
                for (SizeChartValue v : cells.getOrDefault(oldId, List.of())) {
                    values.add(new SizeChartValue(row.getId(), v.getSizeCode(), v.getValue(), v.getNa(), v.getSplitBefore()));
                }
            }
            if (!values.isEmpty()) {
                valueMapper.insertAll(values);
            }
        }
        insertTexts(toPackId, textMapper.selectByPack(fromPackId).stream()
                .filter(t -> !Boolean.TRUE.equals(t.getStandard())).toList());
    }

    /** 生效：用公司标准的段（草稿里没存的、有标准的段）把现在的字存进这一版，没设过的存 ""。返回公司标准最后改的时间 */
    OffsetDateTime freeze(long packId, Standard standard) {
        Set<String> own = textMapper.selectByPack(packId).stream().map(CraftText::getSection).collect(Collectors.toSet());
        List<CraftText> frozen = new ArrayList<>();
        for (CraftSection section : CraftSection.values()) {
            if (section.hasStandard() && !own.contains(section.name())) {
                frozen.add(new CraftText(packId, section.name(), standard.of(section), true));
            }
        }
        insertTexts(packId, frozen);
        return standard.time();
    }

    private void writeRows(long packId, List<SizeChartRowVO> rows) {
        List<SizeChartValue> values = new ArrayList<>();
        int seq = 1;
        for (SizeChartRowVO vo : rows) {
            SizeChartRow row = new SizeChartRow();
            row.setTechPackId(packId);
            row.setSeq(seq++);
            row.setPartName(vo.getPart());
            row.setTolPlus(vo.getTolPlus());
            row.setTolMinus(vo.getTolMinus());
            row.setMeasureMethod(vo.getMethod());
            rowMapper.insert(row);
            Set<String> splits = new HashSet<>(vo.getSplits());
            vo.getValues().forEach((size, v) -> values.add(new SizeChartValue(row.getId(), size,
                    NA.equals(v) ? null : (BigDecimal) v, NA.equals(v), splits.contains(size))));
        }
        if (!values.isEmpty()) {
            valueMapper.insertAll(values);
        }
    }

    private void insertTexts(long packId, List<CraftText> texts) {
        if (texts.isEmpty()) {
            return;
        }
        List<CraftText> rows = texts.stream().map(t -> new CraftText(packId, t.getSection(), t.getContent(),
                Boolean.TRUE.equals(t.getStandard()))).toList();
        textMapper.insertAll(rows);
    }

    /** 尺寸表各码填了几个部位："/" 算填了 */
    static Map<String, Integer> filled(List<SizeChartRowVO> rows, List<String> sizes) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String size : sizes) {
            out.put(size, (int) rows.stream().filter(r -> r.getValues().containsKey(size)).count());
        }
        return out;
    }

    static boolean same(Object a, Object b) {
        if (a instanceof BigDecimal x && b instanceof BigDecimal y) {
            return x.compareTo(y) == 0;
        }
        return Objects.equals(a, b);
    }
}
