package com.lingmao.scm.module.dev.dto;

import com.lingmao.scm.module.biz.dto.AttachmentVO;
import lombok.Data;

import java.util.List;

/**
 * 转成款式时"新建款式"表单的预填（RFC 021 §4）：样衣的字段 + 下拉要显示的名字。
 * 停用的品类、尺码组是 null（表单上重选），停用的颜色不带
 */
@Data
public class SampleStyleDraft {
    private String sampleCode;
    private String name;
    private String brand;
    private Long categoryId;
    private String categoryName;
    private Integer year;
    private String season;
    private String wave;
    private Long designerId;
    private String designerName;
    private Long patternMakerId;
    private String patternMakerName;
    private String source;
    private Long sizeGroupId;
    /** 打样工厂 → 款式的默认加工厂 */
    private Long defaultFactoryId;
    private String defaultFactoryName;
    /** "来自样衣 YY…；面料：…；样衣备注" */
    private String remark;
    private List<Long> colorIds;
    private List<AttachmentVO> images;
}
