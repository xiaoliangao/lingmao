package com.lingmao.scm.module.dev.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.lingmao.scm.common.entity.AuditEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/** 样衣（dev_sample，V72，RFC 021 §2）。图片挂 biz_attachment（SAMPLE / IMAGE），颜色在 dev_sample_color */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("dev_sample")
public class Sample extends AuditEntity {

    /** YY + yyMM + 4 位，只在插入时写 */
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String code;
    private String name;
    /** 字典 brand */
    private String brand;
    private Long categoryId;
    private Integer year;
    /** 字典 season */
    private String season;
    /** 字典 wave */
    private String wave;
    private Long designerId;
    private Long patternMakerId;
    /** 字典 style_source */
    private String source;
    private Long sizeGroupId;
    /** 打样工厂（供应商） */
    private Long sampleFactoryId;
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String fabricDesc;
    private LocalDate sampleDate;
    /** 动作改 */
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private SampleStatus status;
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String eliminateReason;
    private String remark;
    /** 乐观锁：保存、淘汰、恢复时 +1 */
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private Integer version;
}
