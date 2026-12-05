package com.lingmao.scm.module.dev.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.lingmao.scm.common.doc.StatusFlow;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.mybatis.Updates;
import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.common.seq.SerialNoGenerator;
import com.lingmao.scm.module.basic.dto.SizeGroupVO;
import com.lingmao.scm.module.basic.entity.Color;
import com.lingmao.scm.module.basic.service.CategoryService;
import com.lingmao.scm.module.basic.service.ColorService;
import com.lingmao.scm.module.basic.service.SizeGroupService;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.biz.dto.DocActionReq;
import com.lingmao.scm.module.biz.entity.Attachment;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.biz.service.DocLogService;
import com.lingmao.scm.module.dev.dto.SampleColorAlias;
import com.lingmao.scm.module.dev.dto.SampleColorInput;
import com.lingmao.scm.module.dev.dto.SampleColorVO;
import com.lingmao.scm.module.dev.dto.SampleCreatedVO;
import com.lingmao.scm.module.dev.dto.SampleDetailVO;
import com.lingmao.scm.module.dev.dto.SampleQuery;
import com.lingmao.scm.module.dev.dto.SampleRowVO;
import com.lingmao.scm.module.dev.dto.SampleSaveReq;
import com.lingmao.scm.module.dev.dto.SampleStyleDraft;
import com.lingmao.scm.module.dev.entity.Sample;
import com.lingmao.scm.module.dev.entity.SampleColor;
import com.lingmao.scm.module.dev.entity.SampleStatus;
import com.lingmao.scm.module.dev.entity.SampleStyle;
import com.lingmao.scm.module.dev.mapper.SampleColorMapper;
import com.lingmao.scm.module.dev.mapper.SampleMapper;
import com.lingmao.scm.module.dev.mapper.SampleStyleMapper;
import com.lingmao.scm.module.dev.service.SampleService;
import com.lingmao.scm.module.style.dto.StyleCreateReq;
import com.lingmao.scm.module.style.dto.StyleCreateResult;
import com.lingmao.scm.module.style.service.StyleService;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.security.DataScope;
import com.lingmao.scm.security.LoginUser;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.lingmao.scm.module.dev.entity.SampleStatus.CONVERTED;
import static com.lingmao.scm.module.dev.entity.SampleStatus.DEVELOPING;
import static com.lingmao.scm.module.dev.entity.SampleStatus.ELIMINATED;

/**
 * 样衣（RFC 021）。状态只按 FLOW 走；改、淘汰、恢复带版本号（version 对不上 1002）。
 * 转成款式调 StyleService.create（款号、颜色、SKU、图片都照新建款式），和记关联、改状态在一个事务里：哪步失败整个撤销，款号也退回去
 */
@Service
@RequiredArgsConstructor
public class SampleServiceImpl implements SampleService {

    static final StatusFlow<SampleStatus> FLOW = StatusFlow.of(SampleStatus.class)
            .on("edit", DEVELOPING, CONVERTED).to(DEVELOPING, CONVERTED)
            .on("convert", DEVELOPING, CONVERTED).to(CONVERTED)
            .on("eliminate", DEVELOPING, CONVERTED).to(ELIMINATED)
            .on("restore", ELIMINATED).to(DEVELOPING, CONVERTED)
            .build();

    static final String EDIT = "dev:sample:edit";
    static final String CONVERT = "dev:sample:convert";
    static final String PREFIX = "YY";
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyMM");
    private static final int ENABLED = 1;
    /** 字典（同款式，StyleDicts） */
    private static final String BRAND = "brand";
    private static final String SEASON = "season";
    private static final String WAVE = "wave";
    private static final String SOURCE = "style_source";
    private static final String OWN = "OWN";
    private static final String CUSTOMER_SAMPLE = "CUSTOMER_SAMPLE";

    private final SampleMapper sampleMapper;
    private final SampleColorMapper colorMapper;
    private final SampleStyleMapper sampleStyleMapper;
    private final StyleService styleService;
    private final CategoryService categoryService;
    private final SizeGroupService sizeGroupService;
    private final ColorService colorService;
    private final DictDataService dictDataService;
    private final AttachmentService attachmentService;
    private final DocLogService docLogService;
    private final SerialNoGenerator serialNoGenerator;
    private final Clock clock;

    // ---------------------------------------------------------------- 查询

    @Override
    public PageResult<SampleRowVO> page(SampleQuery query) {
        IPage<SampleRowVO> page = sampleMapper.selectRowPage(query.toPage(), query, DataScope.current(query.isMine()));
        List<Long> ids = page.getRecords().stream().map(SampleRowVO::getId).toList();
        Map<Long, AttachmentVO> images = ids.isEmpty() ? Map.of() : attachmentService.firsts(BizType.SAMPLE, ids, Attachment.IMAGE);
        Map<Long, List<SampleColorVO>> colors = ids.isEmpty() ? Map.of() : colorMapper.bySamples(ids).stream()
                .collect(Collectors.groupingBy(SampleColorVO::sampleId));
        page.getRecords().forEach(r -> {
            r.setImage(images.get(r.getId()));
            r.setColors(colors.getOrDefault(r.getId(), List.of()));
        });
        return PageResult.of(page);
    }

    @Override
    public List<String> colorNames(long colorId) {
        return colorMapper.recentNames(colorId);
    }

    @Override
    public List<SampleColorAlias> colorAliases() {
        return colorMapper.aliases();
    }

    @Override
    public SampleDetailVO detail(long id) {
        SampleRowVO row = sampleMapper.selectRow(id);
        if (row == null || !DataScope.current(false).canSee(row.getCreateBy(), row.getDesignerId())) {
            throw new BizException(404, "样衣不存在");
        }
        SampleDetailVO vo = new SampleDetailVO();
        BeanUtils.copyProperties(row, vo);
        vo.setColors(colorMapper.selectBySample(id));
        vo.setImages(attachmentService.list(BizType.SAMPLE, id, Attachment.IMAGE));
        vo.setImage(vo.getImages().isEmpty() ? null : vo.getImages().getFirst());
        vo.setStyles(sampleMapper.selectStyles(id));
        vo.setActions(actions(row.getStatus(), vo.getStyles().size()));
        vo.setLogs(docLogService.list(BizType.SAMPLE, id));
        return vo;
    }

    /** 表里能做的 ∩ 有权限的；删除另算：没转过款的才出 */
    static List<String> actions(SampleStatus status, int styleCount) {
        List<String> out = new ArrayList<>();
        for (String a : FLOW.actions(status)) {
            if (LoginUser.hasAuthority("convert".equals(a) ? CONVERT : EDIT)) {
                out.add(a);
            }
        }
        if (styleCount == 0 && LoginUser.hasAuthority(EDIT)) {
            out.add("delete");
        }
        return out;
    }

    // ---------------------------------------------------------------- 档案

    @Override
    @Transactional
    public SampleCreatedVO create(SampleSaveReq req) {
        Sample s = new Sample();
        fill(s, req, null);
        List<SampleColorInput> colors = resolveColors(req.getColors(), List.of());
        // 字段都查过了再取号
        s.setCode(serialNoGenerator.next(PREFIX + LocalDate.now(clock).format(MONTH), 4));
        s.setStatus(DEVELOPING);
        s.setVersion(0);
        sampleMapper.insert(s);
        insertColors(s.getId(), colors);
        attachmentService.replace(BizType.SAMPLE, s.getId(), Attachment.IMAGE, req.getImages());
        docLogService.add(BizType.SAMPLE, s.getId(), "create", null, DEVELOPING, null);
        return new SampleCreatedVO(s.getId(), s.getCode());
    }

    @Override
    @Transactional
    public int update(long id, SampleSaveReq req) {
        Sample s = lockVisible(id);
        FLOW.next("edit", s.getStatus(), s.getStatus());
        checkVersion(s, req.getVersion());
        List<SampleColorInput> before = colorMapper.selectBySample(id).stream()
                .map(c -> new SampleColorInput(c.colorId(), c.customName())).toList();
        Sample old = new Sample();
        BeanUtils.copyProperties(s, old);
        fill(s, req, old);
        List<SampleColorInput> colors = resolveColors(req.getColors(), before);
        sampleMapper.update(s, Updates.replaceById(s).setSql("version = version + 1"));
        if (!colors.equals(before)) {
            List<Long> keep = colors.stream().map(SampleColorInput::colorId).toList();
            colorMapper.delete(new LambdaQueryWrapper<SampleColor>().eq(SampleColor::getSampleId, id)
                    .notIn(!keep.isEmpty(), SampleColor::getColorId, keep));
            if (!colors.isEmpty()) colorMapper.saveColors(id, colors);
        }
        docLogService.add(BizType.SAMPLE, id, "edit", null);
        return s.getVersion() + 1;
    }

    @Override
    @Transactional
    public void delete(long id) {
        lockVisible(id);
        if (sampleStyleMapper.countBySample(id) > 0) {
            throw new BizException(ErrorCodes.HAS_DOWNSTREAM, "已经转过款式，不能删除，只能淘汰");
        }
        colorMapper.deleteBySample(id);
        attachmentService.deleteByDoc(BizType.SAMPLE, id);
        docLogService.deleteByDoc(BizType.SAMPLE, id);
        sampleMapper.deleteById(id);
    }

    @Override
    @Transactional
    public void eliminate(long id, DocActionReq req) {
        Sample s = lockVisible(id);
        SampleStatus to = FLOW.next("eliminate", s.getStatus());
        checkVersion(s, req.version());
        String reason = req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty()) {
            throw new BizException("请写淘汰原因");
        }
        sampleMapper.update(null, new LambdaUpdateWrapper<Sample>()
                .set(Sample::getStatus, to).set(Sample::getEliminateReason, reason)
                .setSql("version = version + 1").eq(Sample::getId, id));
        docLogService.add(BizType.SAMPLE, id, "eliminate", s.getStatus(), to, reason);
    }

    @Override
    @Transactional
    public void restore(long id, DocActionReq req) {
        Sample s = lockVisible(id);
        SampleStatus to = FLOW.next("restore", s.getStatus(), sampleStyleMapper.countBySample(id) > 0 ? CONVERTED : DEVELOPING);
        checkVersion(s, req.version());
        sampleMapper.update(null, new LambdaUpdateWrapper<Sample>()
                .set(Sample::getStatus, to).set(Sample::getEliminateReason, null)
                .setSql("version = version + 1").eq(Sample::getId, id));
        String reason = req.reason() == null || req.reason().isBlank() ? null : req.reason().strip();
        docLogService.add(BizType.SAMPLE, id, "restore", s.getStatus(), to, reason);
    }

    @Override
    @Transactional
    public List<AttachmentVO> replaceImages(long id, List<AttachmentReq> files) {
        Sample s = lockVisible(id);
        FLOW.next("edit", s.getStatus(), s.getStatus());
        List<AttachmentVO> images = attachmentService.replace(BizType.SAMPLE, id, Attachment.IMAGE, files);
        docLogService.add(BizType.SAMPLE, id, "images", images.size() + " 张");
        return images;
    }

    // ---------------------------------------------------------------- 转成款式

    @Override
    public SampleStyleDraft styleDraft(long id) {
        SampleDetailVO d = detail(id);
        FLOW.next("convert", d.getStatus());
        SampleStyleDraft draft = new SampleStyleDraft();
        draft.setSampleCode(d.getCode());
        draft.setName(d.getName());
        draft.setBrand(d.getBrand());
        draft.setCategoryId(selectable(d.getCategoryId()) ? d.getCategoryId() : null);
        draft.setCategoryName(draft.getCategoryId() == null ? null : d.getCategoryName());
        draft.setYear(d.getYear());
        draft.setSeason(d.getSeason());
        draft.setWave(d.getWave());
        draft.setDesignerId(d.getDesignerId());
        draft.setDesignerName(d.getDesignerName());
        draft.setPatternMakerId(d.getPatternMakerId());
        draft.setPatternMakerName(d.getPatternMakerName());
        draft.setSource(d.getSource());
        draft.setSizeGroupId(enabledSizeGroup(d.getSizeGroupId()) ? d.getSizeGroupId() : null);
        draft.setDefaultFactoryId(d.getSampleFactoryId());
        draft.setDefaultFactoryName(d.getSampleFactoryName());
        draft.setRemark(Stream.of("来自样衣 " + d.getCode(), d.getRemark())
                .filter(Objects::nonNull).collect(Collectors.joining("；")));
        draft.setColorIds(d.getColors().stream().filter(c -> Objects.equals(c.status(), ENABLED)).map(SampleColorVO::colorId).toList());
        draft.setColors(d.getColors().stream().filter(c -> Objects.equals(c.status(), ENABLED))
                .map(c -> new SampleStyleDraft.Color(c.colorId(), c.code(), c.baseName(), c.customName(), c.hex())).toList());
        draft.setImages(d.getImages());
        return draft;
    }

    @Override
    @Transactional
    public StyleCreateResult convert(long id, StyleCreateReq req) {
        Sample s = lockVisible(id);
        SampleStatus to = FLOW.next("convert", s.getStatus());
        StyleCreateResult style = styleService.create(req);
        styleService.linkSample(style.id(), s.getCode());
        SampleStyle link = new SampleStyle();
        link.setSampleId(id);
        link.setStyleId(style.id());
        sampleStyleMapper.insert(link);
        sampleMapper.update(null, new LambdaUpdateWrapper<Sample>()
                .set(Sample::getStatus, to).setSql("version = version + 1").eq(Sample::getId, id));
        docLogService.add(BizType.SAMPLE, id, "convert", s.getStatus(), to, "转成款式 " + style.code());
        return style;
    }

    // ---------------------------------------------------------------- 内部

    /** 锁住这一行再改；不存在、不在范围里 404 */
    private Sample lockVisible(long id) {
        Sample s = sampleMapper.lockById(id);
        if (s == null || !DataScope.current(false).canSee(s.getCreateBy(), s.getDesignerId())) {
            throw new BizException(404, "样衣不存在");
        }
        return s;
    }

    private static void checkVersion(Sample s, Integer version) {
        if (version == null || !version.equals(s.getVersion())) {
            throw new BizException(ErrorCodes.STATE_CHANGED, "样衣刚被别人改过，请刷新后再改");
        }
    }

    /** 字段校验、写进实体。字典、品类、尺码组只在新选的时候查启用（原来就是这个、后来停用了的照样能存） */
    private void fill(Sample s, SampleSaveReq req, Sample old) {
        boolean creating = old == null;
        String source = Objects.requireNonNullElse(trim(req.getSource()), OWN);
        if (CUSTOMER_SAMPLE.equals(source)) {
            throw new BizException("样衣的来源不能选「客户来样」");
        }
        String brand = trim(req.getBrand());
        String season = trim(req.getSeason());
        String wave = trim(req.getWave());
        requireDict(BRAND, brand, creating ? null : old.getBrand(), "品牌");
        requireDict(SEASON, season, creating ? null : old.getSeason(), "季节");
        requireDict(WAVE, wave, creating ? null : old.getWave(), "波段");
        requireDict(SOURCE, source, creating ? null : old.getSource(), "来源");
        if (creating || !Objects.equals(req.getCategoryId(), old.getCategoryId())) {
            categoryService.checkSelectable(req.getCategoryId());
        }
        if (req.getSizeGroupId() != null && (creating || !Objects.equals(req.getSizeGroupId(), old.getSizeGroupId()))
                && !enabledSizeGroup(req.getSizeGroupId())) {
            throw new BizException("这个尺码组已经停用了，请换一个");
        }
        s.setName(trim(req.getName()));
        s.setBrand(brand);
        s.setCategoryId(req.getCategoryId());
        s.setYear(req.getYear());
        s.setSeason(season);
        s.setWave(wave);
        s.setDesignerId(req.getDesignerId());
        s.setPatternMakerId(req.getPatternMakerId());
        s.setSource(source);
        s.setSizeGroupId(req.getSizeGroupId());
        s.setSampleFactoryId(req.getSampleFactoryId());
        s.setSampleDate(req.getSampleDate());
        s.setRemark(trim(req.getRemark()));
    }

    private void requireDict(String type, String value, String previous, String what) {
        if (value == null || Objects.equals(value, previous)) {
            return;
        }
        boolean ok = dictDataService.listByType(type).stream().anyMatch(o -> o.enabled() && o.value().equals(value));
        if (!ok) {
            throw new BizException(400, what + "「" + value + "」不在字典里，或者已经停用了");
        }
    }

    /** 去空、去重；新加的颜色要启用的，原来就有的停用了也照样留着 */
    /**
     * 颜色整组：不能重复选；新加的要存在、启用。名字（RFC 024 §9，一个颜色能有几个叫法，但一个名字只指一个颜色）：
     * 和基础资料一样的名字当没改；一个样衣里两个颜色不能叫同一个名字；不能叫基础资料里另一个颜色的名字
     * （只查这次新起、改了的名字：基础资料后来建了同名颜色，老样衣不至于存不了）。before 是改之前的颜色（新建传空）。
     */
    private List<SampleColorInput> resolveColors(List<SampleColorInput> input, List<SampleColorInput> before) {
        List<SampleColorInput> raw = input == null ? List.of() : input.stream()
                .map(c -> new SampleColorInput(c.colorId(), trim(c.name()))).toList();
        List<Long> ids = raw.stream().map(SampleColorInput::colorId).distinct().toList();
        if (ids.size() != raw.size()) throw new BizException(400, "同一个样衣不能重复选颜色");
        Map<Long, Color> found = ids.isEmpty() ? Map.of() : colorService.byIds(ids);
        List<Long> had = before.stream().map(SampleColorInput::colorId).toList();
        for (Long colorId : ids) {
            if (had.contains(colorId)) continue;
            Color c = found.get(colorId);
            if (c == null) {
                throw new BizException("选的颜色有一个不存在了，可能刚被删了，请刷新");
            }
            if (!Objects.equals(c.getStatus(), ENABLED)) {
                throw new BizException("颜色 " + c.getCode() + " " + c.getName() + " 已经停用了");
            }
        }
        List<SampleColorInput> colors = raw.stream().map(c -> {
            Color base = found.get(c.colorId());
            return base != null && c.name() != null && c.name().equals(base.getName()) ? new SampleColorInput(c.colorId(), null) : c;
        }).toList();
        checkColorNames(colors, found, before);
        return colors;
    }

    private void checkColorNames(List<SampleColorInput> colors, Map<Long, Color> found, List<SampleColorInput> before) {
        Map<String, Color> seen = new HashMap<>();
        for (SampleColorInput c : colors) {
            Color base = found.get(c.colorId());
            if (base == null) continue;
            String shown = c.name() != null ? c.name() : base.getName();
            Color dup = seen.putIfAbsent(shown, base);
            if (dup != null) {
                throw new BizException("这个样衣上 " + dup.getCode() + " 和 " + base.getCode() + " 都叫「" + shown + "」，改个名字区分开");
            }
        }
        List<SampleColorInput> renamed = colors.stream().filter(c -> c.name() != null && !before.contains(c)).toList();
        if (renamed.isEmpty()) return;
        Map<String, Color> taken = colorService.byNames(renamed.stream().map(SampleColorInput::name).distinct().toList());
        for (SampleColorInput c : renamed) {
            Color other = taken.get(c.name());
            if (other != null && !other.getId().equals(c.colorId())) {
                throw new BizException("「" + c.name() + "」是基础资料里的另一个颜色 " + other.getCode() + "，要用它就直接选 " + other.getCode() + "，不用改名");
            }
        }
    }

    private void insertColors(long sampleId, List<SampleColorInput> colors) {
        int seq = 1;
        for (SampleColorInput color : colors) {
            colorMapper.insert(new SampleColor(sampleId, color.colorId(), seq++, color.name()));
        }
    }

    private boolean selectable(Long categoryId) {
        try {
            categoryService.checkSelectable(categoryId);
            return true;
        } catch (BizException e) {
            return false;
        }
    }

    private boolean enabledSizeGroup(Long sizeGroupId) {
        if (sizeGroupId == null) {
            return false;
        }
        SizeGroupVO g = sizeGroupService.getById(sizeGroupId);
        return g.status() != null && g.status() == ENABLED;
    }

    private static String trim(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
