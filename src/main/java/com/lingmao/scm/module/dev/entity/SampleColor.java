package com.lingmao.scm.module.dev.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 样衣颜色（dev_sample_color，主键 sample_id + color_id）：跟着样衣整组替换 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("dev_sample_color")
public class SampleColor {
    private Long sampleId;
    private Long colorId;
    private Integer seq;
    private String name;
}
