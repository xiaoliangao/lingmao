package com.lingmao.scm.module.style.service.impl;

import com.lingmao.scm.common.excel.ImportPreview;
import com.lingmao.scm.common.excel.ImportSource;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.springframework.dao.DataIntegrityViolationException;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.lingmao.scm.common.doc.FieldChange;
import com.lingmao.scm.common.doc.FieldDiff;
import com.lingmao.scm.common.doc.StatusCas;
import com.lingmao.scm.common.doc.StatusFlow;
import com.lingmao.scm.common.excel.Excel;
import com.lingmao.scm.common.excel.ImportResult;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.mybatis.Updates;
import com.lingmao.scm.common.page.Keywords;
import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.config.TradeFeature;
import com.lingmao.scm.module.basic.dto.ColorOption;
import com.lingmao.scm.module.basic.dto.SizeGroupVO;
import com.lingmao.scm.module.basic.entity.Color;
import com.lingmao.scm.module.basic.service.CategoryService;
import com.lingmao.scm.module.basic.service.ColorService;
import com.lingmao.scm.module.basic.service.SizeGroupService;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.biz.dto.DocLogVO;
import com.lingmao.scm.module.biz.entity.Attachment;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.biz.service.DocLogService;
import com.lingmao.scm.module.style.dto.SkuPriceBatch;
import com.lingmao.scm.module.style.dto.SkuSelection;
import com.lingmao.scm.module.style.dto.StyleColorInput;
import com.lingmao.scm.module.style.dto.StyleColorVO;
import com.lingmao.scm.module.style.dto.StyleCreateReq;
import com.lingmao.scm.module.style.dto.StyleCreateResult;
import com.lingmao.scm.module.style.dto.StyleDetailVO;
import com.lingmao.scm.module.style.dto.StyleListVO;
import com.lingmao.scm.module.style.dto.StyleOrderInfo;
import com.lingmao.scm.module.style.dto.StylePackInfo;
import com.lingmao.scm.module.style.dto.StylePickQuery;
import com.lingmao.scm.module.style.dto.StylePickVO;
import com.lingmao.scm.module.style.dto.StyleQuery;
import com.lingmao.scm.module.style.dto.StyleRef;
import com.lingmao.scm.module.style.dto.StyleSaveReq;
import com.lingmao.scm.module.style.dto.StyleSkuSaveReq;
import com.lingmao.scm.module.style.dto.StyleSkuVO;
import com.lingmao.scm.module.style.entity.Style;
import com.lingmao.scm.module.style.entity.StyleColor;
import com.lingmao.scm.module.style.entity.StyleSku;
import com.lingmao.scm.module.style.entity.StyleStatus;
import com.lingmao.scm.module.style.entity.TechPackStatus;
import com.lingmao.scm.module.style.mapper.StyleColorMapper;
import com.lingmao.scm.module.style.mapper.StyleMapper;
import com.lingmao.scm.module.style.mapper.StyleSkuMapper;
import com.lingmao.scm.module.style.service.StyleService;
import com.lingmao.scm.module.supplier.dto.SupplierRef;
import com.lingmao.scm.module.supplier.service.SupplierService;
import com.lingmao.scm.module.system.service.UserService;
import com.lingmao.scm.security.FieldPermissions;
import com.lingmao.scm.security.LineScope;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.lingmao.scm.module.style.entity.StyleStatus.DISABLED;
import static com.lingmao.scm.module.style.entity.StyleStatus.DRAFT;
import static com.lingmao.scm.module.style.entity.StyleStatus.ENABLED;

/**
 * 款式（RFC 005）。状态规则只写在 FLOW 里；改状态一律比较并交换，每个动作写一条操作记录（STYLE）。
 * 加颜色、排颜色、去颜色、生成 SKU、改尺码组、删除先锁款式这一行（StyleMapper.lockById），同一款的这些改动排队做
 */
@Service
@RequiredArgsConstructor
public class StyleServiceImpl implements StyleService {

    /** 启用要有启用的 SKU（不在表里，enable 里查） */
    static final StatusFlow<StyleStatus> FLOW = StatusFlow.of(StyleStatus.class)
            .on("enable", DRAFT, DISABLED).to(ENABLED)
            .on("disable", ENABLED).to(DISABLED)
            .build();

    /** 设计附件在 biz_attachment 里的分组（RFC 005 §2） */
    static final String DESIGN = "DESIGN";

    static final int ENABLED_FLAG = 1;
    static final int DISABLED_FLAG = 0;

    private static final String NOT_FOUND = "款式不存在，可能已经被删除了";

    private final StyleMapper styleMapper;
    private final StyleColorMapper styleColorMapper;
    private final StyleSkuMapper styleSkuMapper;
    private final StyleCodes codes;
    private final StyleDicts dicts;
    private final StyleCategories categories;
    private final SkuGenerator skuGenerator;
    private final StyleExcel styleExcel;
    private final CategoryService categoryService;
    private final ColorService colorService;
    private final SizeGroupService sizeGroupService;
    private final SupplierService supplierService;
    private final UserService userService;
    private final TradeFeature tradeFeature;
    private final AttachmentService attachmentService;
    private final DocLogService docLogService;

    // ------------------------------------------------------------------ 查

    @Override
    public PageResult<StyleListVO> page(StyleQuery query) {
        query.setKeyword(trim(query.getKeyword()));
        IPage<StyleListVO> page = styleMapper.selectListPage(query.toPage(), query, Keywords.codes(query.getKeyword()),
                categories.withDescendants(query.getCategoryId()), LineScope.current());
        List<StyleListVO> rows = page.getRecords();
        List<Long> ids = rows.stream().map(StyleListVO::getId).toList();
        Map<Long, AttachmentVO> images = mainImages(ids);
        Map<Long, List<ColorOption>> colors = colorChips(ids, false);
        Map<Long, String> designers = userService.nicknames(rows.stream().map(StyleListVO::getDesignerId)
                .filter(Objects::nonNull).collect(Collectors.toSet()));
        for (StyleListVO row : rows) {
            row.setImage(images.get(row.getId()));
            row.setColors(colors.getOrDefault(row.getId(), List.of()));
            row.setDesignerName(nameOf(designers, row.getDesignerId()));
        }
        return PageResult.of(page);
    }

    @Override
    public StyleDetailVO detail(long id) {
        Style s = getEntity(id);
        StyleDetailVO vo = new StyleDetailVO();
        BeanUtils.copyProperties(s, vo);
        StyleCategories.Index index = categories.index();
        vo.setCategoryName(index.name(s.getCategoryId()));
        vo.setCategoryPath(index.path(s.getCategoryId()));
        Map<Long, String> names = userService.nicknames(Stream.of(s.getDesignerId(), s.getPatternMakerId(), s.getCreateBy())
                .filter(Objects::nonNull).collect(Collectors.toSet()));
        vo.setDesignerName(nameOf(names, s.getDesignerId()));
        vo.setPatternMakerName(nameOf(names, s.getPatternMakerId()));
        vo.setCreateByName(nameOf(names, s.getCreateBy()));
        SizeGroupVO sizeGroup = sizeGroupService.getById(s.getSizeGroupId());
        vo.setSizeGroupName(sizeGroup.name());
        vo.setSizes(sizeGroup.sizes());
        if (s.getDefaultFactoryId() != null) {
            SupplierRef factory = supplierService.getRef(s.getDefaultFactoryId());
            vo.setDefaultFactoryCode(factory.code());
            vo.setDefaultFactoryName(factory.shortName());
        }
        vo.setColors(colorVOs(id));
        vo.setSkuCount(Math.toIntExact(styleSkuMapper.selectCount(new LambdaQueryWrapper<StyleSku>().eq(StyleSku::getStyleId, id))));
        vo.setImages(attachmentService.list(BizType.STYLE, id, Attachment.IMAGE));
        vo.setImage(mainImages(List.of(id)).get(id));
        vo.setMissingColorImages((int) vo.getColors().stream().filter(c -> c.status() == ENABLED_FLAG && c.image() == null).count());
        vo.setTagPriceMax(styleMapper.maxTagPrice(id));
        vo.setActions(actions(s));
        return vo;
    }

    /** 当前用户能做的 = 转换表允许的 ∩ 有权限的（架构 §4.2） */
    static List<String> actions(Style s) {
        List<String> actions = new ArrayList<>();
        if (StylePerms.has(StylePerms.EDIT)) {
            actions.addAll(FLOW.actions(s.getStatus()));
            actions.add("edit");
        }
        if (StylePerms.has(StylePerms.REMOVE)) {
            actions.add("remove");
        }
        return actions;
    }

    @Override
    public String codePreview(String styleClass, Long designerId, String brand, Long categoryId, Integer year) {
        dicts.require(StyleDicts.STYLE_CLASS, trim(styleClass), null, "大类");
        return codes.preview(new StyleCodes.Input(trim(styleClass), designerId, trim(brand), categoryId, year));
    }

    @Override
    public List<DocLogVO> logs(long id) {
        getEntity(id);
        return docLogService.list(BizType.STYLE, id);
    }

    // ------------------------------------------------------------------ 新建、保存、删除

    @Override
    @Transactional
    public StyleCreateResult create(StyleCreateReq req) {
        Style s = new Style();
        fill(s, req, null);
        s.setProductLine(lineFor(s.getStyleClass()));
        Map<Long, AttachmentReq> images = colorImages(req.getColors());
        List<Color> colors = resolveColors(List.copyOf(images.keySet()));
        List<String> sizes = sizeGroupService.getById(s.getSizeGroupId()).sizes();
        // 字段都查过了再取号：前面报错时不碰流水那一行的锁
        String code = req.getCodeMode() == StyleCreateReq.CodeMode.MANUAL
                ? codes.manual(req.getCode())
                : codes.take(new StyleCodes.Input(s.getStyleClass(), s.getDesignerId(), s.getBrand(), s.getCategoryId(), s.getYear()));
        s.setCode(code);
        s.setStatus(DRAFT);
        s.setTechPackStatus(TechPackStatus.NONE);
        try {
            styleMapper.insert(s);
        } catch (DuplicateKeyException e) {
            throw new BizException(StyleCodes.DUPLICATE);   // 同一时间别人手填了同一个款号
        }
        insertColors(s.getId(), colors, 1, images);
        if (req.getImages() != null && !req.getImages().isEmpty()) {
            attachmentService.replace(BizType.STYLE, s.getId(), Attachment.IMAGE, req.getImages());
        }
        if (req.getPrices() != null && FieldPermissions.has(FieldPermissions.COST)) validatePrice(req.getPrices().getCostPrice());
        List<String> skus = skuGenerator.generate(s, colors, sizes, req.getPrices());
        styleMapper.refreshTagPrice(s.getId());
        docLogService.add(BizType.STYLE, s.getId(), "create", null, DRAFT, skus.isEmpty() ? null : "生成 " + skus.size() + " 个 SKU");
        return new StyleCreateResult(s.getId(), code, skus.size());
    }

    @Override
    @Transactional
    public void linkSample(long id, String sampleNo) {
        styleMapper.update(null, new LambdaUpdateWrapper<Style>()
                .set(Style::getSampleNo, sampleNo).eq(Style::getId, id));
    }

    @Override
    @Transactional
    public void update(long id, StyleSaveReq req) {
        lock(id);
        Style s = getEntity(id);
        if (!Objects.equals(trim(req.getStyleClass()), s.getStyleClass())) {
            throw new BizException("大类建好就不能改：款号开头就是大类");
        }
        if (!Objects.equals(req.getSizeGroupId(), s.getSizeGroupId()) && hasSkus(id)) {
            throw new BizException("已生成 SKU，不能换尺码组。还没下过订单的，先在「颜色尺码」里删掉 SKU 再换");
        }
        Style old = new Style();
        BeanUtils.copyProperties(s, old);
        fill(s, req, old);
        styleMapper.update(s, Updates.replaceById(s));
        docLogService.add(BizType.STYLE, id, "update", null, styleDiff(old, s));
    }

    /**
     * 款式"修改"改了哪些字段（RFC 016 §3），叫法照款式表单；大类不能改，不列。人、品类、尺码组、面料、加工厂存名字，
     * 只有变了的才去查。参考成本价要"看成本"才看得到值
     */
    private List<FieldChange> styleDiff(Style before, Style after) {
        StyleCategories.Index index = categories.index();
        Map<Long, String> people = userService.nicknames(Stream.of(before.getDesignerId(), after.getDesignerId(),
                        before.getPatternMakerId(), after.getPatternMakerId())
                .filter(Objects::nonNull).collect(Collectors.toSet()));
        return FieldDiff.of(before, after)
                .field("name", "款式名称", Style::getName)
                .field("aliasName", "简称", Style::getAliasName)
                .field("designerId", "设计师", Style::getDesignerId, people::get)
                .field("patternMakerId", "版师", Style::getPatternMakerId, people::get)
                .field("brand", "品牌", Style::getBrand, dicts.labels(StyleDicts.BRAND)::get)
                .field("categoryId", "品类", Style::getCategoryId, index::path)
                .field("source", "来源", Style::getSource, dicts.labels(StyleDicts.SOURCE)::get)
                .field("customerStyleNo", "客户款号", Style::getCustomerStyleNo)
                .field("year", "年份", Style::getYear)
                .field("season", "季节", Style::getSeason, dicts.labels(StyleDicts.SEASON)::get)
                .field("wave", "波段", Style::getWave, dicts.labels(StyleDicts.WAVE)::get)
                .field("styleTag", "风格", Style::getStyleTag, dicts.labels(StyleDicts.STYLE_TAG)::get)
                .field("series", "系列", Style::getSeries, dicts.labels(StyleDicts.SERIES)::get)
                .field("gender", "性别", Style::getGender, dicts.labels(StyleDicts.GENDER)::get)
                .add("sizeGroupId", "尺码组", changed(before, after, Style::getSizeGroupId, this::sizeGroupName, true),
                        changed(before, after, Style::getSizeGroupId, this::sizeGroupName, false))
                .add("defaultFactoryId", "默认加工厂", changed(before, after, Style::getDefaultFactoryId, this::factoryName, true),
                        changed(before, after, Style::getDefaultFactoryId, this::factoryName, false))
                .field("launchDate", "上市日期", Style::getLaunchDate)
                .field("execStandard", "执行标准", Style::getExecStandard, dicts.labels(StyleDicts.EXEC_STANDARD)::get)
                .field("safetyCategory", "安全类别", Style::getSafetyCategory, dicts.labels(StyleDicts.SAFETY_CATEGORY)::get)
                .field("composition", "成分", Style::getComposition)
                .field("remark", "备注", Style::getRemark)
                .list();
    }

    /** id 变了才查名字（before 取改前的，否则改后的）；没变两边都给 null，FieldDiff.add 就不记 */
    private static String changed(Style before, Style after, Function<Style, Long> id, Function<Long, String> name, boolean takeBefore) {
        Long b = id.apply(before);
        Long a = id.apply(after);
        if (Objects.equals(b, a)) return null;
        Long target = takeBefore ? b : a;
        return target == null ? null : name.apply(target);
    }

    private String sizeGroupName(Long id) {
        return sizeGroupService.getById(id).name();
    }

    /** 写"编码 简称"：简称可能重名，换成同简称的另一家只写简称就看不出来 */
    private String factoryName(Long id) {
        SupplierRef f = supplierService.getRef(id);
        return f.code() + " " + Objects.requireNonNullElse(f.shortName(), f.name());
    }

    @Override
    @Transactional
    public void delete(long id) {
        lock(id);
        getEntity(id);
        // 先删本域的子表，再删挂在款式上的图、记录，最后删款式（RFC 005 §4）。
        // 哪一步被外键拦住（SKU 被需求订单、款式被资料包、价格档案引用了）整个回滚，前面删的都还在
        styleSkuMapper.delete(new LambdaQueryWrapper<StyleSku>().eq(StyleSku::getStyleId, id));
        styleColors(id).forEach(color -> attachmentService.deleteByDoc(BizType.STYLE_COLOR, color.getId()));
        styleColorMapper.delete(new LambdaQueryWrapper<StyleColor>().eq(StyleColor::getStyleId, id));
        attachmentService.deleteByDoc(BizType.STYLE, id);
        docLogService.deleteByDoc(BizType.STYLE, id);
        styleMapper.deleteById(id);
    }

    @Override
    @Transactional
    public void enable(long id) {
        lock(id);
        Style s = getEntity(id);
        StyleStatus to = FLOW.next("enable", s.getStatus());
        boolean hasEnabledSku = styleSkuMapper.exists(new LambdaQueryWrapper<StyleSku>()
                .eq(StyleSku::getStyleId, id).eq(StyleSku::getStatus, ENABLED_FLAG));
        if (!hasEnabledSku) {
            throw new BizException("还没有启用的 SKU，不能启用：先在「颜色尺码」里加颜色、生成 SKU");
        }
        colorVOs(id).stream().filter(c -> c.status() == ENABLED_FLAG && c.image() == null).findFirst().ifPresent(c -> {
            throw new BizException("颜色 " + c.code() + " " + c.name() + " 还没有图");
        });
        StatusCas.update(styleMapper, new Style(), StatusCas.of(Style::getId, id, Style::getStatus, s.getStatus(), to));
        docLogService.add(BizType.STYLE, id, "enable", s.getStatus(), to, null);
    }

    @Override
    @Transactional
    public void disable(long id) {
        Style s = getEntity(id);
        StyleStatus to = FLOW.next("disable", s.getStatus());
        StatusCas.update(styleMapper, new Style(), StatusCas.of(Style::getId, id, Style::getStatus, s.getStatus(), to));
        docLogService.add(BizType.STYLE, id, "disable", s.getStatus(), to, null);
    }

    // ------------------------------------------------------------------ 颜色

    @Override
    @Transactional
    public void addColors(long id, List<StyleColorInput> input) {
        lock(id);
        getEntity(id);
        List<StyleColor> existing = styleColors(id);
        Set<Long> have = existing.stream().map(StyleColor::getColorId).collect(Collectors.toSet());
        Map<Long, AttachmentReq> images = colorImages(input);
        List<Color> colors = resolveColors(List.copyOf(images.keySet()));
        List<String> dup = colors.stream().filter(c -> have.contains(c.getId())).map(Color::getName).toList();
        if (!dup.isEmpty()) {
            throw new BizException("已经有这个颜色了：" + String.join("、", dup));
        }
        int next = existing.stream().mapToInt(StyleColor::getSeq).max().orElse(0) + 1;
        insertColors(id, colors, next, images);
        docLogService.add(BizType.STYLE, id, "addColors", colorNames(colors));
    }

    @Override
    @Transactional
    public AttachmentVO replaceColorImage(long id, long colorId, AttachmentReq file) {
        lock(id);
        getEntity(id);
        StyleColor color = getStyleColor(id, colorId);
        requireColorImage(file);
        return attachmentService.replace(BizType.STYLE_COLOR, color.getId(), Attachment.IMAGE, List.of(file)).getFirst();
    }

    private static final java.util.regex.Pattern COLOR_IMAGE = java.util.regex.Pattern.compile("(?i)[^?#]+\\.(jpe?g|png|webp|gif)(?:\\?[^#]*)?");

    private static void requireColorImage(AttachmentReq file) {
        if (file == null || file.getUrl() == null || !COLOR_IMAGE.matcher(file.getUrl()).matches()) {
            throw new BizException(400, "请上传颜色图片");
        }
    }

    private static Map<Long, AttachmentReq> colorImages(List<StyleColorInput> colors) {
        Map<Long, AttachmentReq> images = new LinkedHashMap<>();
        if (colors == null) return images;
        for (StyleColorInput color : colors) {
            if (color == null || color.colorId() == null) throw new BizException(400, "请选择颜色");
            if (color.image() != null) requireColorImage(color.image());
            if (images.containsKey(color.colorId())) throw new BizException(400, "不能重复选颜色");
            images.put(color.colorId(), color.image());
        }
        return images;
    }

    @Override
    @Transactional
    public void reorderColors(long id, List<Long> colorIds) {
        lock(id);
        getEntity(id);
        List<StyleColor> existing = styleColors(id);
        List<Long> order = colorIds.stream().filter(Objects::nonNull).distinct().toList();
        Set<Long> have = existing.stream().map(StyleColor::getColorId).collect(Collectors.toSet());
        if (order.size() != existing.size() || !have.containsAll(order)) {
            throw new BizException(ErrorCodes.STATE_CHANGED, "颜色刚被别人改过，请刷新后再排");
        }
        Map<Long, StyleColor> byColor = existing.stream().collect(Collectors.toMap(StyleColor::getColorId, Function.identity()));
        for (int i = 0; i < order.size(); i++) {
            StyleColor sc = byColor.get(order.get(i));
            if (sc.getSeq() != i + 1) {
                styleColorMapper.update(null, new LambdaUpdateWrapper<StyleColor>()
                        .set(StyleColor::getSeq, i + 1).eq(StyleColor::getId, sc.getId()));
            }
        }
        docLogService.add(BizType.STYLE, id, "sortColors", null);
    }

    @Override
    @Transactional
    public void enableColor(long id, long colorId) {
        setColorStatus(id, colorId, ENABLED_FLAG, "enableColor");
    }

    @Override
    @Transactional
    public void disableColor(long id, long colorId) {
        setColorStatus(id, colorId, DISABLED_FLAG, "disableColor");
    }

    @Override
    @Transactional
    public void removeColor(long id, long colorId) {
        lock(id);
        getEntity(id);
        StyleColor sc = getStyleColor(id, colorId);
        boolean used = styleSkuMapper.exists(new LambdaQueryWrapper<StyleSku>()
                .eq(StyleSku::getStyleId, id).eq(StyleSku::getColorId, colorId));
        if (used) {
            throw new BizException("这个颜色已经生成了 SKU，只能停用。确实要去掉的，先删掉它的 SKU");
        }
        attachmentService.deleteByDoc(BizType.STYLE_COLOR, sc.getId());
        styleColorMapper.deleteById(sc.getId());
        docLogService.add(BizType.STYLE, id, "removeColor", colorNames(List.of(colorService.getById(colorId))));
    }

    // ------------------------------------------------------------------ SKU

    @Override
    public List<StyleSkuVO> skus(long id) {
        Style s = getEntity(id);
        List<StyleSku> skus = styleSkuMapper.selectList(new LambdaQueryWrapper<StyleSku>().eq(StyleSku::getStyleId, id));
        Map<Long, Integer> colorOrder = new HashMap<>();
        styleColors(id).forEach(sc -> colorOrder.put(sc.getColorId(), sc.getSeq()));
        List<String> sizes = sizeGroupService.getById(s.getSizeGroupId()).sizes();
        Map<Long, Color> colors = colorService.byIds(skus.stream().map(StyleSku::getColorId).collect(Collectors.toSet()));
        Comparator<StyleSku> order = Comparator
                .comparing((StyleSku k) -> colorOrder.getOrDefault(k.getColorId(), Integer.MAX_VALUE))
                .thenComparing(k -> indexOrLast(sizes, k.getSizeCode()))
                .thenComparing(StyleSku::getCode);
        return skus.stream().sorted(order).map(k -> {
            Color c = colors.get(k.getColorId());
            return new StyleSkuVO(k.getId(), k.getCode(), k.getColorId(), c == null ? null : c.getCode(),
                    c == null ? null : c.getName(), c == null ? null : c.getHex(), k.getSizeCode(), k.getBarcode(),
                    k.getTagPrice(), k.getListPrice(), FieldPermissions.has(FieldPermissions.COST) ? k.getCostPrice() : null,
                    k.getAgentPrice(), k.getBarePrice(), k.getBaseSalePrice(), k.getGuidePrice(), k.getStatus());
        }).toList();
    }

    /**
     * 启用的颜色 × 尺码组的全部尺码，已有的跳过（RFC 005 §5）。颜色在基础资料里停用了的也跳过：停用的不能再新用（RFC 003 §2）
     */
    @Override
    @Transactional
    public int generateSkus(long id, SkuSelection selection) {
        lock(id);
        Style s = getEntity(id);
        List<StyleColor> enabled = styleColors(id).stream().filter(sc -> sc.getStatus() == ENABLED_FLAG).toList();
        Map<Long, Color> found = colorService.byIds(enabled.stream().map(StyleColor::getColorId).toList());
        List<Color> colors = enabled.stream().map(sc -> found.get(sc.getColorId()))
                .filter(c -> c != null && c.getStatus() == ENABLED_FLAG).toList();
        if (colors.isEmpty()) {
            throw new BizException("还没有启用的颜色：先加颜色，再生成 SKU");
        }
        List<String> sizes = sizeGroupService.getById(s.getSizeGroupId()).sizes();
        if (selection != null && selection.colorIds() != null && !selection.colorIds().isEmpty()) {
            colors = colors.stream().filter(c -> selection.colorIds().contains(c.getId())).toList();
        }
        if (selection != null && selection.sizeCodes() != null && !selection.sizeCodes().isEmpty()) {
            sizes = sizes.stream().filter(selection.sizeCodes()::contains).toList();
        }
        List<String> created = skuGenerator.generate(s, colors, sizes, null);
        if (!created.isEmpty()) {
            docLogService.add(BizType.STYLE, id, "generate", codesText(created));
        }
        return created.size();
    }

    @Override
    @Transactional
    public int switchSizeGroup(long id, long sizeGroupId) {
        lock(id);
        Style s = getEntity(id);
        SizeGroupVO to = sizeGroupService.getById(sizeGroupId);
        if (Objects.equals(s.getSizeGroupId(), sizeGroupId)) {
            throw new BizException("款式现在就是「" + to.name() + "」，不用换");
        }
        if (to.status() == null || to.status() != ENABLED_FLAG) {
            throw new BizException("尺码组「" + to.name() + "」已经停用了，请换一个");
        }
        String from = s.getSizeGroupId() == null ? "" : sizeGroupName(s.getSizeGroupId());
        List<StyleSku> old = styleSkuMapper.selectList(new LambdaQueryWrapper<StyleSku>()
                .eq(StyleSku::getStyleId, id).orderByAsc(StyleSku::getId));
        Map<Long, Map<String, BigDecimal>> prices = uniformPrices(old);
        Map<Long, Color> colorNames = colorService.byIds(old.stream().map(StyleSku::getColorId).distinct().toList());
        for (StyleSku sku : old) {
            try {
                styleSkuMapper.deleteById(sku.getId());
            } catch (DataIntegrityViolationException e) {
                // 被需求订单、生产单、库存这些引用了（外键拦住），整个回滚；说是哪个 SKU
                Color c = colorNames.get(sku.getColorId());
                throw new BizException(sku.getSizeCode() + " " + (c == null ? sku.getCode() : c.getName())
                        + " 已经下过单，不能换尺码组");
            }
        }
        styleMapper.update(new Style(), new LambdaUpdateWrapper<Style>().set(Style::getSizeGroupId, sizeGroupId).eq(Style::getId, id));
        s.setSizeGroupId(sizeGroupId);

        List<StyleColor> enabled = styleColors(id).stream().filter(sc -> sc.getStatus() == ENABLED_FLAG).toList();
        Map<Long, Color> found = colorService.byIds(enabled.stream().map(StyleColor::getColorId).toList());
        List<Color> colors = enabled.stream().map(sc -> found.get(sc.getColorId()))
                .filter(c -> c != null && c.getStatus() == ENABLED_FLAG).toList();
        List<String> created = colors.isEmpty() ? List.of() : skuGenerator.generate(s, colors, to.sizes(), null);
        prices.forEach((colorId, values) -> {
            if (values.isEmpty()) {
                return;
            }
            LambdaUpdateWrapper<StyleSku> update = new LambdaUpdateWrapper<StyleSku>().eq(StyleSku::getStyleId, id)
                    .eq(StyleSku::getColorId, colorId);
            values.forEach((field, value) -> update.set(PRICE_COLUMNS.get(field), value));
            styleSkuMapper.update(new StyleSku(), update);
        });
        styleMapper.refreshTagPrice(id);
        docLogService.add(BizType.STYLE, id, "update", "换尺码组 " + from + " → " + to.name() + "，重新生成 " + created.size() + " 个 SKU");
        return created.size();
    }

    /** 每个颜色的哪几项价格在原来的 SKU 上都一样（都没填的不算）：颜色 id → 价格字段 → 那个价 */
    static Map<Long, Map<String, BigDecimal>> uniformPrices(List<StyleSku> skus) {
        Map<Long, Map<String, BigDecimal>> out = new LinkedHashMap<>();
        Map<Long, List<StyleSku>> byColor = skus.stream().collect(Collectors.groupingBy(StyleSku::getColorId, LinkedHashMap::new,
                Collectors.toList()));
        byColor.forEach((colorId, list) -> {
            Map<String, BigDecimal> same = new LinkedHashMap<>();
            PRICE_GETTERS.forEach((field, getter) -> {
                BigDecimal first = getter.apply(list.getFirst());
                boolean uniform = first != null && list.stream().allMatch(k -> {
                    BigDecimal v = getter.apply(k);
                    return v != null && v.compareTo(first) == 0;
                });
                if (uniform) {
                    same.put(field, first);
                }
            });
            out.put(colorId, same);
        });
        return out;
    }

    private static final Map<String, java.util.function.Function<StyleSku, BigDecimal>> PRICE_GETTERS = new LinkedHashMap<>();
    private static final Map<String, com.baomidou.mybatisplus.core.toolkit.support.SFunction<StyleSku, ?>> PRICE_COLUMNS = new HashMap<>();

    static {
        PRICE_GETTERS.put("tagPrice", StyleSku::getTagPrice);
        PRICE_GETTERS.put("listPrice", StyleSku::getListPrice);
        PRICE_GETTERS.put("costPrice", StyleSku::getCostPrice);
        PRICE_GETTERS.put("agentPrice", StyleSku::getAgentPrice);
        PRICE_GETTERS.put("barePrice", StyleSku::getBarePrice);
        PRICE_GETTERS.put("baseSalePrice", StyleSku::getBaseSalePrice);
        PRICE_GETTERS.put("guidePrice", StyleSku::getGuidePrice);
        PRICE_COLUMNS.put("tagPrice", StyleSku::getTagPrice);
        PRICE_COLUMNS.put("listPrice", StyleSku::getListPrice);
        PRICE_COLUMNS.put("costPrice", StyleSku::getCostPrice);
        PRICE_COLUMNS.put("agentPrice", StyleSku::getAgentPrice);
        PRICE_COLUMNS.put("barePrice", StyleSku::getBarePrice);
        PRICE_COLUMNS.put("baseSalePrice", StyleSku::getBaseSalePrice);
        PRICE_COLUMNS.put("guidePrice", StyleSku::getGuidePrice);
    }

    @Override
    @Transactional
    public void updateSku(long id, long skuId, StyleSkuSaveReq req) {
        lock(id);
        getEntity(id);
        StyleSku sku = getSku(id, skuId);
        StyleSku old = new StyleSku();
        BeanUtils.copyProperties(sku, old);
        String barcode = trim(req.getBarcode());
        if (barcode != null) {
            StyleSku owner = styleSkuMapper.selectOne(new LambdaQueryWrapper<StyleSku>()
                    .eq(StyleSku::getBarcode, barcode).ne(StyleSku::getId, skuId));
            if (owner != null) {
                throw new BizException("条码 " + barcode + " 已经给了 SKU " + owner.getCode());
            }
        }
        sku.setBarcode(barcode);
        BeanUtils.copyProperties(req, sku, "barcode", "costPrice");
        if (FieldPermissions.has(FieldPermissions.COST)) {
            validatePrice(req.getCostPrice());
            sku.setCostPrice(req.getCostPrice());
        }
        try {
            styleSkuMapper.update(sku, Updates.replaceById(sku));
        } catch (DuplicateKeyException e) {
            throw new BizException("条码 " + barcode + " 刚被别的 SKU 用了");
        }
        styleMapper.refreshTagPrice(id);
        logSkuChange(id, old, sku);
    }

    private static final Map<String, BiConsumer<StyleSku, BigDecimal>> PRICE_FIELDS = Map.of(
            "tagPrice", StyleSku::setTagPrice,
            "listPrice", StyleSku::setListPrice,
            "costPrice", StyleSku::setCostPrice,
            "agentPrice", StyleSku::setAgentPrice,
            "barePrice", StyleSku::setBarePrice,
            "baseSalePrice", StyleSku::setBaseSalePrice,
            "guidePrice", StyleSku::setGuidePrice);

    @Override
    @Transactional
    public int updatePrices(long id, SkuPriceBatch req) {
        lock(id);
        getEntity(id);
        Map<String, BigDecimal> prices = new HashMap<>(req.prices());
        if (!FieldPermissions.has(FieldPermissions.COST)) prices.remove("costPrice");
        prices.forEach((key, v) -> {
            if (!PRICE_FIELDS.containsKey(key)) throw new BizException(400, "不认识的价格字段 " + key);
            validatePrice(v);
        });
        List<Long> ids = req.skuIds().stream().distinct().toList();
        List<StyleSku> skus = styleSkuMapper.selectList(new LambdaQueryWrapper<StyleSku>()
                .eq(StyleSku::getStyleId, id).in(StyleSku::getId, ids).orderByAsc(StyleSku::getId));
        if (skus.size() != ids.size()) throw new BizException(400, "所选 SKU 必须都属于这个款式");
        int changed = 0;
        for (StyleSku sku : skus) {
            StyleSku old = new StyleSku();
            BeanUtils.copyProperties(sku, old);
            prices.forEach((key, value) -> PRICE_FIELDS.get(key).accept(sku, value));
            if (skuDiff(old, sku).isEmpty()) continue;
            styleSkuMapper.update(sku, Updates.replaceById(sku));
            logSkuChange(id, old, sku);
            changed++;
        }
        if (changed > 0 && prices.containsKey("tagPrice")) styleMapper.refreshTagPrice(id);
        return changed;
    }

    private static void validatePrice(BigDecimal value) {
        if (value != null && (value.signum() < 0 || value.scale() > 2 || value.precision() - (long) value.scale() > 12)) {
            throw new BizException(400, "价格须为非负数，最多 12 位整数和 2 位小数");
        }
    }

    private void logSkuChange(long id, StyleSku old, StyleSku sku) {
        docLogService.add(BizType.STYLE, id, "updateSku", sku.getCode(), skuDiff(old, sku));
    }

    private static List<FieldChange> skuDiff(StyleSku old, StyleSku sku) {
        return FieldDiff.of(old, sku)
                .field("barcode", "条码", StyleSku::getBarcode)
                .field("tagPrice", "吊牌价", StyleSku::getTagPrice)
                .field("listPrice", "标价", StyleSku::getListPrice)
                .masked("costPrice", "成本价", StyleSku::getCostPrice, FieldPermissions.COST)
                .field("agentPrice", "代理价", StyleSku::getAgentPrice)
                .field("barePrice", "裸价", StyleSku::getBarePrice)
                .field("baseSalePrice", "基础售价", StyleSku::getBaseSalePrice)
                .field("guidePrice", "指导价", StyleSku::getGuidePrice)
                .list();
    }

    @Override
    @Transactional
    public void deleteSku(long id, long skuId) {
        lock(id);
        getEntity(id);
        StyleSku sku = getSku(id, skuId);
        styleSkuMapper.deleteById(skuId);   // 被需求订单、生产单、库存引用了，外键拦住 → 1005
        styleMapper.refreshTagPrice(id);
        docLogService.add(BizType.STYLE, id, "deleteSku", sku.getCode());
    }

    @Override
    @Transactional
    public void enableSku(long id, long skuId) {
        setSkuStatus(id, skuId, ENABLED_FLAG, "enableSku");
    }

    @Override
    @Transactional
    public void disableSku(long id, long skuId) {
        setSkuStatus(id, skuId, DISABLED_FLAG, "disableSku");
    }

    // ------------------------------------------------------------------ 图片、附件

    @Override
    @Transactional
    public List<AttachmentVO> replaceImages(long id, List<AttachmentReq> files) {
        getEntity(id);
        List<AttachmentVO> images = attachmentService.replace(BizType.STYLE, id, Attachment.IMAGE, files);
        docLogService.add(BizType.STYLE, id, "images", images.size() + " 张");
        return images;
    }

    @Override
    @Transactional
    public List<AttachmentVO> replaceFiles(long id, List<AttachmentReq> files) {
        getEntity(id);
        List<AttachmentVO> saved = attachmentService.replace(BizType.STYLE, id, DESIGN, files);
        docLogService.add(BizType.STYLE, id, "files", saved.size() + " 个");
        return saved;
    }

    // ------------------------------------------------------------------ 选款式、导入导出

    @Override
    public PageResult<StylePickVO> pick(StylePickQuery query) {
        query.setKeyword(trim(query.getKeyword()));
        // 品牌按名称搜：字典里名称对得上的品牌 value 交给 SQL（款式上存的是 value）
        List<String> brands = query.getKeyword() == null ? List.of() : dicts.valuesLabelled(StyleDicts.BRAND, query.getKeyword());
        IPage<StylePickVO> page = styleMapper.selectPickPage(query.toPage(), query, Keywords.codes(query.getKeyword()),
                categories.withDescendants(query.getCategoryId()), brands, LineScope.current());
        List<StylePickVO> rows = page.getRecords();
        List<Long> ids = rows.stream().map(StylePickVO::getId).toList();
        Map<Long, AttachmentVO> images = mainImages(ids);
        Map<Long, List<ColorOption>> colors = colorChips(ids, true);
        for (StylePickVO row : rows) {
            row.setImage(images.get(row.getId()));
            row.setColors(colors.getOrDefault(row.getId(), List.of()));
        }
        return PageResult.of(page);
    }

    @Override
    public byte[] importTemplate() {
        return styleExcel.template();
    }

    @Override
    public ImportResult importExcel(ImportSource source) {
        return styleExcel.importFile(source);
    }

    @Override
    public ImportPreview importPreview(ImportSource source) {
        return styleExcel.preview(source);
    }

    @Override
    public byte[] export(StyleQuery query) {
        return styleExcel.export(exportIds(query), false);
    }

    @Override
    public byte[] exportPrices(StyleQuery query) {
        return styleExcel.export(exportIds(query), true);
    }

    private List<Long> exportIds(StyleQuery query) {
        query.setKeyword(trim(query.getKeyword()));
        List<Long> ids = styleMapper.selectIds(query, Keywords.codes(query.getKeyword()),
                categories.withDescendants(query.getCategoryId()), Excel.MAX_EXPORT_ROWS + 1, LineScope.current());
        if (ids.size() > Excel.MAX_EXPORT_ROWS) {
            throw new BizException("要导出的超过 " + Excel.MAX_EXPORT_ROWS / 10_000 + " 万行了，请缩小筛选范围再导出");
        }
        return ids;
    }

    // ------------------------------------------------------------------ 给别的域

    @Override
    public void checkUsable(long id) {
        Style s = getEntity(id);
        if (s.getStatus() == DISABLED) {
            throw new BizException("款式 " + s.getCode() + " 现在是「" + s.getStatus().getLabel() + "」，不能再用");
        }
    }

    @Override
    public boolean visible(long id) {
        Style s = styleMapper.selectOne(new LambdaQueryWrapper<Style>().select(Style::getProductLine).eq(Style::getId, id));
        return s != null && LineScope.current().canSee(s.getProductLine());
    }

    @Override
    public Map<Long, String> productLines(Collection<Long> ids) {
        List<Long> distinct = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
        Map<Long, String> lines = new HashMap<>();
        if (!distinct.isEmpty()) {
            styleMapper.selectList(new LambdaQueryWrapper<Style>().select(Style::getId, Style::getProductLine).in(Style::getId, distinct))
                    .forEach(s -> lines.put(s.getId(), s.getProductLine()));
        }
        return lines;
    }

    @Override
    public Map<Long, StyleRef> refs(Collection<Long> ids) {
        List<Long> distinct = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
        // 一律给 HashMap：调用方拿行上可能为空的 styleId（物料价）直接 get，Map.of() 的 get(null) 会抛空指针
        Map<Long, StyleRef> refs = new HashMap<>();
        if (distinct.isEmpty()) {
            return refs;
        }
        styleMapper.selectList(new LambdaQueryWrapper<Style>()
                        .select(Style::getId, Style::getCode, Style::getName)
                        .in(Style::getId, distinct))
                .forEach(s -> refs.put(s.getId(), new StyleRef(s.getId(), s.getCode(), s.getName())));
        return refs;
    }

    @Override
    public StylePackInfo packInfo(long id) {
        StylePackInfo info = packInfos(List.of(id)).get(id);
        if (info == null || !visible(id)) {
            throw new BizException(404, NOT_FOUND);
        }
        return info;
    }

    @Override
    public Map<Long, StylePackInfo> packInfos(Collection<Long> ids) {
        List<Long> distinct = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
        Map<Long, StylePackInfo> infos = new HashMap<>();
        if (distinct.isEmpty()) {
            return infos;
        }
        Map<Long, List<Long>> colors = styleColorMapper.selectList(new LambdaQueryWrapper<StyleColor>()
                        .in(StyleColor::getStyleId, distinct)
                        .eq(StyleColor::getStatus, ENABLED_FLAG)
                        .orderByAsc(StyleColor::getStyleId, StyleColor::getSeq, StyleColor::getId))
                .stream().collect(Collectors.groupingBy(StyleColor::getStyleId, LinkedHashMap::new,
                        Collectors.mapping(StyleColor::getColorId, Collectors.toList())));
        for (Style s : styleMapper.selectByIds(distinct)) {
            infos.put(s.getId(), new StylePackInfo(s.getId(), s.getCode(), s.getName(), s.getAliasName(), s.getYear(),
                    s.getSeason(), s.getSampleNo(), s.getSizeGroupId(), colors.getOrDefault(s.getId(), List.of()),
                    s.getTagPrice(), s.getDefaultFactoryId(), s.getName(), s.getComposition(), s.getStatus()));
        }
        return infos;
    }

    @Override
    public Map<Long, StyleOrderInfo> orderInfos(Collection<Long> ids) {
        List<Long> distinct = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
        Map<Long, StyleOrderInfo> infos = new LinkedHashMap<>();
        if (distinct.isEmpty()) {
            return infos;
        }
        Map<Long, Style> styles = styleMapper.selectByIds(distinct).stream()
                .collect(Collectors.toMap(Style::getId, Function.identity()));
        Map<Long, List<StyleColor>> styleColors = styleColorMapper.selectList(new LambdaQueryWrapper<StyleColor>()
                        .in(StyleColor::getStyleId, distinct)
                        .orderByAsc(StyleColor::getStyleId, StyleColor::getSeq, StyleColor::getId))
                .stream().collect(Collectors.groupingBy(StyleColor::getStyleId));
        Map<Long, List<StyleSku>> skus = styleSkuMapper.selectList(new LambdaQueryWrapper<StyleSku>()
                        .in(StyleSku::getStyleId, distinct))
                .stream().collect(Collectors.groupingBy(StyleSku::getStyleId));
        Set<Long> colorIds = new HashSet<>();
        styleColors.values().forEach(list -> list.forEach(sc -> colorIds.add(sc.getColorId())));
        skus.values().forEach(list -> list.forEach(k -> colorIds.add(k.getColorId())));
        Map<Long, Color> colors = colorService.byIds(colorIds);
        Map<Long, AttachmentVO> images = mainImages(distinct);
        var sizeGroups = sizeGroupService.getByIds(styles.values().stream().map(Style::getSizeGroupId).toList());
        for (Long id : distinct) {
            Style s = styles.get(id);
            if (s == null) {
                continue;
            }
            List<String> sizes = sizeGroups.get(s.getSizeGroupId()).sizes();
            List<StyleColor> onStyle = styleColors.getOrDefault(id, List.of());
            Map<Long, Integer> colorOrder = new HashMap<>();
            onStyle.forEach(sc -> colorOrder.put(sc.getColorId(), sc.getSeq()));
            List<StyleOrderInfo.Color> colorList = onStyle.stream().map(sc -> {
                Color c = colors.get(sc.getColorId());
                return new StyleOrderInfo.Color(sc.getColorId(), c == null ? null : c.getCode(), c == null ? null : c.getName(),
                        c == null ? null : c.getHex(), Integer.valueOf(ENABLED_FLAG).equals(sc.getStatus()));
            }).toList();
            List<StyleOrderInfo.Sku> skuList = skus.getOrDefault(id, List.of()).stream()
                    .sorted(Comparator.comparing((StyleSku k) -> colorOrder.getOrDefault(k.getColorId(), Integer.MAX_VALUE))
                            .thenComparing(k -> indexOrLast(sizes, k.getSizeCode()))
                            .thenComparing(StyleSku::getCode))
                    .map(k -> new StyleOrderInfo.Sku(k.getId(), k.getColorId(), k.getSizeCode(), k.getCode(),
                            Integer.valueOf(ENABLED_FLAG).equals(k.getStatus()), k.getTagPrice()))
                    .toList();
            infos.put(id, new StyleOrderInfo(id, s.getCode(), s.getName(), s.getAliasName(), images.get(id), s.getStatus(),
                    s.getTechPackStatus(), sizes, colorList, skuList, s.getTagPrice(), s.getDefaultFactoryId()));
        }
        return infos;
    }

    @Override
    public Map<Long, Long> styleIdsOfSkus(Collection<Long> skuIds) {
        List<Long> distinct = skuIds == null ? List.of() : skuIds.stream().filter(Objects::nonNull).distinct().toList();
        Map<Long, Long> styles = new HashMap<>();
        if (!distinct.isEmpty()) {
            styleSkuMapper.selectList(new LambdaQueryWrapper<StyleSku>()
                            .select(StyleSku::getId, StyleSku::getStyleId)
                            .in(StyleSku::getId, distinct))
                    .forEach(k -> styles.put(k.getId(), k.getStyleId()));
        }
        return styles;
    }

    @Override
    public Map<String, Long> idsByCodes(Collection<String> codes) {
        List<String> upper = codes == null ? List.of() : codes.stream().filter(Objects::nonNull)
                .map(c -> c.strip().toUpperCase(Locale.ROOT)).distinct().toList();
        Map<String, Long> ids = new HashMap<>();
        if (upper.isEmpty()) {
            return ids;
        }
        String placeholders = IntStream.range(0, upper.size()).mapToObj(i -> "{" + i + "}").collect(Collectors.joining(","));
        styleMapper.selectList(new LambdaQueryWrapper<Style>()
                        .select(Style::getId, Style::getCode)
                        .apply("upper(code) IN (" + placeholders + ")", upper.toArray()))
                .forEach(st -> ids.put(st.getCode().toUpperCase(Locale.ROOT), st.getId()));
        return ids;
    }

    @Override
    public Map<String, Long> idsBySkuCodes(Collection<String> codes) {
        List<String> upper = codes == null ? List.of() : codes.stream().filter(Objects::nonNull)
                .map(c -> c.strip().toUpperCase(Locale.ROOT)).distinct().toList();
        Map<String, Long> ids = new HashMap<>();
        if (upper.isEmpty()) return ids;
        String placeholders = IntStream.range(0, upper.size()).mapToObj(i -> "{" + i + "}").collect(Collectors.joining(","));
        styleSkuMapper.selectList(new LambdaQueryWrapper<StyleSku>()
                        .select(StyleSku::getCode, StyleSku::getStyleId)
                        .apply("upper(code) IN (" + placeholders + ")", upper.toArray()))
                .forEach(k -> ids.put(k.getCode().toUpperCase(Locale.ROOT), k.getStyleId()));
        return ids;
    }

    @Override
    public void updateTechPackStatus(long styleId, TechPackStatus status) {
        int updated = styleMapper.update(new Style(), new LambdaUpdateWrapper<Style>()
                .set(Style::getTechPackStatus, status)
                .eq(Style::getId, styleId));
        if (updated == 0) {
            throw new BizException(404, NOT_FOUND);
        }
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 款式自己的列（新建、修改共用，RFC 005 §6）。old 是修改前的（新建传 null）：没改的字典值、品类、尺码组、主力面料，
     * 后来停用了也照样留着；新选的要启用。默认加工厂只当默认值，不查状态（架构 A23）
     */
    private void fill(Style s, StyleSaveReq req, Style old) {
        String source = Objects.requireNonNullElse(trim(req.getSource()), StyleDicts.OWN);
        String customerStyleNo = trim(req.getCustomerStyleNo());
        tradeFeature.rejectIfOff(StyleDicts.CUSTOMER_SAMPLE.equals(source), "来源「客户来样」");
        tradeFeature.rejectIfOff(req.getCustomerId() != null, "客户");
        tradeFeature.rejectIfOff(customerStyleNo != null, "客户款号");

        String styleClass = trim(req.getStyleClass());
        String brand = trim(req.getBrand());
        String season = trim(req.getSeason());
        String wave = trim(req.getWave());
        String styleTag = trim(req.getStyleTag());
        String series = trim(req.getSeries());
        String gender = trim(req.getGender());
        String execStandard = trim(req.getExecStandard());
        String safetyCategory = trim(req.getSafetyCategory());
        boolean creating = old == null;
        dicts.require(StyleDicts.STYLE_CLASS, styleClass, creating ? null : old.getStyleClass(), "大类");
        dicts.require(StyleDicts.BRAND, brand, creating ? null : old.getBrand(), "品牌");
        dicts.require(StyleDicts.SEASON, season, creating ? null : old.getSeason(), "季节");
        dicts.require(StyleDicts.WAVE, wave, creating ? null : old.getWave(), "波段");
        dicts.require(StyleDicts.STYLE_TAG, styleTag, creating ? null : old.getStyleTag(), "风格");
        dicts.require(StyleDicts.SERIES, series, creating ? null : old.getSeries(), "系列");
        dicts.require(StyleDicts.GENDER, gender, creating ? null : old.getGender(), "性别");
        dicts.require(StyleDicts.SOURCE, source, creating ? null : old.getSource(), "来源");
        dicts.require(StyleDicts.EXEC_STANDARD, execStandard, creating ? null : old.getExecStandard(), "执行标准");
        dicts.require(StyleDicts.SAFETY_CATEGORY, safetyCategory, creating ? null : old.getSafetyCategory(), "安全类别");

        if (creating || !Objects.equals(req.getCategoryId(), old.getCategoryId())) {
            categoryService.checkSelectable(req.getCategoryId());
        }
        if (creating || !Objects.equals(req.getSizeGroupId(), old.getSizeGroupId())) {
            SizeGroupVO group = sizeGroupService.getById(req.getSizeGroupId());
            if (group.status() == null || group.status() != ENABLED_FLAG) {
                throw new BizException("尺码组「" + group.name() + "」已经停用了，请换一个");
            }
        }

        s.setName(trim(req.getName()));
        s.setAliasName(trim(req.getAliasName()));
        s.setStyleClass(styleClass);
        s.setBrand(brand);
        s.setCategoryId(req.getCategoryId());
        s.setYear(req.getYear());
        s.setSeason(season);
        s.setWave(wave);
        s.setStyleTag(styleTag);
        s.setSeries(series);
        s.setGender(gender);
        s.setDesignerId(req.getDesignerId());
        s.setPatternMakerId(req.getPatternMakerId());
        s.setSource(source);
        s.setCustomerId(req.getCustomerId());
        s.setCustomerStyleNo(customerStyleNo);
        s.setSizeGroupId(req.getSizeGroupId());
        s.setComposition(trim(req.getComposition()));
        s.setExecStandard(execStandard);
        s.setSafetyCategory(safetyCategory);
        s.setDefaultFactoryId(req.getDefaultFactoryId());
        s.setLaunchDate(req.getLaunchDate());
        s.setRemark(trim(req.getRemark()));
    }

    /** 选的颜色：都要存在、启用；重复的去掉，保持选的顺序 */
    private List<Color> resolveColors(List<Long> colorIds) {
        List<Long> ids = colorIds == null ? List.of() : colorIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, Color> found = colorService.byIds(ids);
        List<Color> colors = new ArrayList<>();
        for (Long colorId : ids) {
            Color color = found.get(colorId);
            if (color == null) {
                throw new BizException("选的颜色有一个不存在了，可能刚被删了，请刷新");
            }
            if (color.getStatus() == null || color.getStatus() != ENABLED_FLAG) {
                throw new BizException("颜色 " + color.getCode() + " " + color.getName() + " 已经停用了");
            }
            colors.add(color);
        }
        return colors;
    }

    /** 按给的顺序接在 firstSeq 后面；同一时间别人加了同一个颜色由 uk_sty_style_color 拦住 */
    private void insertColors(long styleId, List<Color> colors, int firstSeq, Map<Long, AttachmentReq> images) {
        int seq = firstSeq;
        for (Color color : colors) {
            StyleColor sc = new StyleColor();
            sc.setStyleId(styleId);
            sc.setColorId(color.getId());
            sc.setSeq(seq++);
            sc.setStatus(ENABLED_FLAG);
            try {
                styleColorMapper.insert(sc);
                AttachmentReq image = images.get(color.getId());
                if (image != null) attachmentService.replace(BizType.STYLE_COLOR, sc.getId(), Attachment.IMAGE, List.of(image));
            } catch (DuplicateKeyException e) {
                throw new BizException("已经有这个颜色了：" + color.getName());
            }
        }
    }

    @Override
    public Map<Long, AttachmentVO> mainImages(Collection<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        List<StyleColor> colors = styleColorMapper.selectList(new LambdaQueryWrapper<StyleColor>()
                .in(StyleColor::getStyleId, ids).eq(StyleColor::getStatus, ENABLED_FLAG)
                .orderByAsc(StyleColor::getStyleId, StyleColor::getSeq, StyleColor::getId));
        Map<Long, AttachmentVO> images = attachmentService.firsts(BizType.STYLE_COLOR,
                colors.stream().map(StyleColor::getId).toList(), Attachment.IMAGE);
        Map<Long, AttachmentVO> result = new HashMap<>();
        for (StyleColor color : colors) {
            AttachmentVO image = images.get(color.getId());
            if (image != null) result.putIfAbsent(color.getStyleId(), image);
        }
        List<Long> missing = ids.stream().filter(id -> !result.containsKey(id)).distinct().toList();
        if (!missing.isEmpty()) result.putAll(attachmentService.firsts(BizType.STYLE, missing, Attachment.IMAGE));
        return result;
    }

    private List<StyleColor> styleColors(long styleId) {
        return styleColorMapper.selectList(new LambdaQueryWrapper<StyleColor>()
                .eq(StyleColor::getStyleId, styleId)
                .orderByAsc(StyleColor::getSeq, StyleColor::getId));
    }

    private List<StyleColorVO> colorVOs(long styleId) {
        List<StyleColor> rows = styleColors(styleId);
        Map<Long, Color> colors = colorService.byIds(rows.stream().map(StyleColor::getColorId).toList());
        Map<Long, AttachmentVO> images = attachmentService.firsts(BizType.STYLE_COLOR, rows.stream().map(StyleColor::getId).toList(), Attachment.IMAGE);
        Map<Long, Long> skuCounts = styleSkuMapper.selectList(new LambdaQueryWrapper<StyleSku>()
                        .select(StyleSku::getColorId).eq(StyleSku::getStyleId, styleId))
                .stream().collect(Collectors.groupingBy(StyleSku::getColorId, Collectors.counting()));
        return rows.stream().map(sc -> {
            Color c = colors.get(sc.getColorId());
            return new StyleColorVO(sc.getColorId(), c == null ? null : c.getCode(), c == null ? null : c.getName(),
                    c == null ? null : c.getHex(), sc.getSeq(), sc.getStatus(), c == null ? null : c.getStatus(),
                    Math.toIntExact(skuCounts.getOrDefault(sc.getColorId(), 0L)), images.get(sc.getId()));
        }).toList();
    }

    /** 一批款式的颜色色块，按顺序；onlyEnabled：只要在款式上启用的（选款式弹窗） */
    private Map<Long, List<ColorOption>> colorChips(List<Long> styleIds, boolean onlyEnabled) {
        if (styleIds.isEmpty()) {
            return Map.of();
        }
        List<StyleColor> rows = styleColorMapper.selectList(new LambdaQueryWrapper<StyleColor>()
                .in(StyleColor::getStyleId, styleIds)
                .eq(onlyEnabled, StyleColor::getStatus, ENABLED_FLAG)
                .orderByAsc(StyleColor::getStyleId, StyleColor::getSeq));
        Map<Long, Color> colors = colorService.byIds(rows.stream().map(StyleColor::getColorId).collect(Collectors.toSet()));
        Map<Long, List<ColorOption>> chips = new LinkedHashMap<>();
        for (StyleColor sc : rows) {
            Color c = colors.get(sc.getColorId());
            if (c != null) {
                chips.computeIfAbsent(sc.getStyleId(), k -> new ArrayList<>()).add(ColorOption.from(c));
            }
        }
        return chips;
    }

    private void setColorStatus(long id, long colorId, int status, String action) {
        lock(id);
        getEntity(id);
        StyleColor sc = getStyleColor(id, colorId);
        styleColorMapper.update(null, new LambdaUpdateWrapper<StyleColor>().set(StyleColor::getStatus, status).eq(StyleColor::getId, sc.getId()));
        docLogService.add(BizType.STYLE, id, action, colorNames(List.of(colorService.getById(colorId))));
    }

    private void setSkuStatus(long id, long skuId, int status, String action) {
        lock(id);
        getEntity(id);
        StyleSku sku = getSku(id, skuId);
        styleSkuMapper.update(new StyleSku(), new LambdaUpdateWrapper<StyleSku>().set(StyleSku::getStatus, status).eq(StyleSku::getId, skuId));
        styleMapper.refreshTagPrice(id);
        docLogService.add(BizType.STYLE, id, action, sku.getCode());
    }

    private boolean hasSkus(long styleId) {
        return styleSkuMapper.exists(new LambdaQueryWrapper<StyleSku>().eq(StyleSku::getStyleId, styleId));
    }

    private void lock(long id) {
        if (styleMapper.lockById(id) == null) {
            throw new BizException(404, NOT_FOUND);
        }
    }

    /** 不存在、不在我的品类线里都是 404（RFC 013 §2）：详情、各个动作、给别的域的 checkUsable 都从这里取 */
    Style getEntity(long id) {
        Style s = styleMapper.selectById(id);
        if (s == null || !LineScope.current().canSee(s.getProductLine())) {
            throw new BizException(404, NOT_FOUND);
        }
        return s;
    }

    /**
     * 新建款式的品类线 = 大类的品类线（RFC 013 §2）。大类还没设品类线的不让建：放错了线别的线的人就看得到；
     * 不是我的线的大类也不让建（建了自己就看不到了）。导入逐行报，用 StyleExcel 里的同一条规则
     */
    String lineFor(String styleClass) {
        String line = dicts.lineOf(styleClass);
        if (line == null) {
            throw new BizException("大类「" + styleClass + "」还没设品类线：先到 管理后台 › 字典 › 款式大类 里设");
        }
        if (!LineScope.current().canSee(line)) {
            throw new BizException("大类「" + styleClass + "」属于你看不到的品类线，不能建这个大类的款");
        }
        return line;
    }

    /** 颜色要在这个款式上，不然当不存在 */
    private StyleColor getStyleColor(long styleId, long colorId) {
        StyleColor sc = styleColorMapper.selectOne(new LambdaQueryWrapper<StyleColor>()
                .eq(StyleColor::getStyleId, styleId).eq(StyleColor::getColorId, colorId));
        if (sc == null) {
            throw new BizException(404, "这个款式上没有这个颜色，可能刚被去掉了，请刷新");
        }
        return sc;
    }

    /** SKU 要属于这个款式，不然当不存在 */
    private StyleSku getSku(long styleId, long skuId) {
        StyleSku sku = styleSkuMapper.selectById(skuId);
        if (sku == null || !sku.getStyleId().equals(styleId)) {
            throw new BizException(404, "SKU 不存在，可能刚被删了，请刷新");
        }
        return sku;
    }

    private static int indexOrLast(List<String> sizes, String size) {
        int i = sizes.indexOf(size);
        return i < 0 ? Integer.MAX_VALUE : i;
    }

    private static String colorNames(List<Color> colors) {
        return colors.stream().map(c -> c.getCode() + " " + c.getName()).collect(Collectors.joining("、"));
    }

    private static String codesText(List<String> codes) {
        String text = String.join("、", codes);
        return text.length() <= 400 ? text : text.substring(0, 400) + "…（共 " + codes.size() + " 个）";
    }

    /** 按 id 取名字；id 为空返回 null（nicknames 空集合时给的是 Map.of()，get(null) 会抛空指针） */
    static String nameOf(Map<Long, String> names, Long id) {
        return id == null ? null : names.get(id);
    }

    static String trim(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
