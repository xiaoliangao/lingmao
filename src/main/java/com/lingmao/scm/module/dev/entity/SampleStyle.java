package com.lingmao.scm.module.dev.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.OffsetDateTime;

/** 样衣转出的款式（dev_sample_style）：一个样衣能转几个款（Q06），一个款只来自一个样衣；外键让转出的款式删不掉 */
@Data
@TableName("dev_sample_style")
public class SampleStyle {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long sampleId;
    private Long styleId;
    @TableField(fill = FieldFill.INSERT)
    private Long createBy;
    @TableField(fill = FieldFill.INSERT)
    private OffsetDateTime createTime;
}
