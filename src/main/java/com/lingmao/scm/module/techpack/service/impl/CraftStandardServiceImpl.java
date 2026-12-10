package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.common.excel.Excel;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.biz.entity.BizType;
import com.lingmao.scm.module.biz.service.AttachmentService;
import com.lingmao.scm.module.system.dto.FileVO;
import com.lingmao.scm.module.system.service.SysConfigService;
import com.lingmao.scm.module.system.service.UserService;
import com.lingmao.scm.module.techpack.dto.CraftStandardForm;
import com.lingmao.scm.module.techpack.dto.CraftStandardFromExcelVO;
import com.lingmao.scm.module.techpack.dto.CraftStandardVO;
import com.lingmao.scm.module.techpack.dto.CraftTextForm;
import com.lingmao.scm.module.techpack.entity.CraftSection;
import com.lingmao.scm.module.techpack.mapper.CraftStandardMapper;
import com.lingmao.scm.module.techpack.service.CraftStandardService;
import com.lingmao.scm.module.techpack.service.impl.CraftContents.Standard;
import com.lingmao.scm.security.LoginUser;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.Workbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class CraftStandardServiceImpl implements CraftStandardService {

    static final String REF_MEASURE = "REF_MEASURE";
    static final String REF_NEEDLE = "REF_NEEDLE";
    static final long DOC_ID = 0;
    private static final Set<String> REF_TYPES = Set.of("xls", "xlsx", "pdf");

    private final CraftContents craftContents;
    private final CraftStandardMapper standardMapper;
    private final CraftImporter craftImporter;
    private final AttachmentService attachmentService;
    private final SysConfigService sysConfigService;
    private final UserService userService;
    private final JsonMapper json;
    private final Clock clock;

    @Override
    public CraftStandardVO get() {
        Standard standard = craftContents.standard();
        CraftStandardVO vo = new CraftStandardVO();
        List<CraftTextForm> texts = new ArrayList<>();
        for (CraftSection section : CraftSection.values()) {
            if (section.hasStandard()) {
                CraftTextForm t = new CraftTextForm();
                t.setSection(section.name());
                t.setContent(standard.of(section));
                texts.add(t);
            }
        }
        vo.setTexts(texts);
        vo.setTitleFormat(titleFormat());
        vo.setLogo(file(CraftExporter.LOGO));
        vo.setRefMeasure(file(REF_MEASURE));
        vo.setRefNeedle(file(REF_NEEDLE));
        vo.setUpdateTime(standard.time());
        if (standard.updateBy() != null) {
            vo.setUpdateByName(userService.nicknames(Set.of(standard.updateBy())).get(standard.updateBy()));
        }
        return vo;
    }

    @Override
    @Transactional
    public void save(CraftStandardForm form) {
        Map<CraftSection, String> texts = new EnumMap<>(CraftSection.class);
        for (CraftTextForm t : form.getTexts()) {
            CraftSection section = CraftSection.of(t.getSection())
                    .orElseThrow(() -> new BizException(400, "工艺说明没有「" + t.getSection() + "」这一段"));
            if (!section.hasStandard()) {
                throw new BizException(400, "「" + section.getLabel() + "」每款自己填，没有公司标准");
            }
            if (texts.put(section, CraftContents.normText(t.getContent())) != null) {
                throw new BizException(400, "「" + section.getLabel() + "」发了两次");
            }
        }
        String title = form.getTitleFormat().strip();
        if (title.isEmpty() || title.length() > 40) {
            throw new BizException("标题格式要写 1 到 40 个字");
        }
        check(form.getLogo(), TechPackFiles.IMAGE_TYPES, "logo 只收图片（jpg、png、webp）");
        check(form.getRefMeasure(), REF_TYPES, "测量方法参考文件只收 xls、xlsx、pdf");
        check(form.getRefNeedle(), REF_TYPES, "用针与针距参考文件只收 xls、xlsx、pdf");

        OffsetDateTime now = OffsetDateTime.now(clock);
        Long by = LoginUser.currentUserId();
        for (CraftSection section : CraftSection.values()) {
            if (section.hasStandard()) {
                standardMapper.upsert(section.name(), texts.getOrDefault(section, ""), by, now);
            }
        }
        sysConfigService.put(CraftExporter.TITLE_KEY, json.writeValueAsString(title));
        attachmentService.replace(BizType.CRAFT_STANDARD, DOC_ID, CraftExporter.LOGO, one(form.getLogo()));
        attachmentService.replace(BizType.CRAFT_STANDARD, DOC_ID, REF_MEASURE, one(form.getRefMeasure()));
        attachmentService.replace(BizType.CRAFT_STANDARD, DOC_ID, REF_NEEDLE, one(form.getRefNeedle()));
    }

    @Override
    public CraftStandardFromExcelVO fromExcel(InputStream file) {
        try (Workbook workbook = Excel.openAny(file)) {
            return craftImporter.standardTexts(workbook);
        } catch (IOException e) {
            throw new UncheckedIOException("读工艺单失败", e);
        }
    }

    private String titleFormat() {
        String raw = sysConfigService.get(CraftExporter.TITLE_KEY);
        if (raw == null) {
            return CraftExporter.DEFAULT_TITLE;
        }
        try {
            String value = json.readValue(raw, String.class);
            return value == null || value.isBlank() ? CraftExporter.DEFAULT_TITLE : value;
        } catch (RuntimeException e) {
            return CraftExporter.DEFAULT_TITLE;
        }
    }

    private FileVO file(String category) {
        List<AttachmentVO> files = attachmentService.list(BizType.CRAFT_STANDARD, DOC_ID, category);
        if (files.isEmpty()) {
            return null;
        }
        AttachmentVO a = files.getFirst();
        return new FileVO(a.url(), a.thumbUrl(), a.name(), a.size() == null ? 0 : a.size());
    }

    private static void check(AttachmentReq file, Set<String> types, String message) {
        if (file != null && !types.contains(TechPackFiles.extension(file.getUrl()))) {
            throw new BizException(message);
        }
    }

    private static List<AttachmentReq> one(AttachmentReq file) {
        return file == null ? List.of() : List.of(file);
    }
}
