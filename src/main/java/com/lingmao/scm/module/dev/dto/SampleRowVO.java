package com.lingmao.scm.module.dev.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.lingmao.scm.module.biz.dto.AttachmentVO;
import com.lingmao.scm.module.dev.entity.SampleStatus;
import lombok.Data;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** 样衣列表的一行（详情也从它起） */
@Data
public class SampleRowVO {
    private Long id;
    private String code;
    private String name;
    /** 主图（第一张），没有是 null */
    private AttachmentVO image;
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
    private String sizeGroupName;
    /** 打样工厂 */
    private Long sampleFactoryId;
    private String sampleFactoryName;
    /** 依样衣顺序排列的颜色。 */
    private List<SampleColorVO> colors;
    private LocalDate sampleDate;
    private SampleStatus status;
    private String eliminateReason;
    private String remark;
    private Integer version;
    /** 转出了几个款 */
    private Integer styleCount;
    private Long createBy;
    private String createByName;
    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ssXXX", timezone = "Asia/Shanghai")
    private OffsetDateTime createTime;
}
