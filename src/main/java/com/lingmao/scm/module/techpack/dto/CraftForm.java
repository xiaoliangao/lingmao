package com.lingmao.scm.module.techpack.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/** 保存时的工艺单（前端 CraftForm）：整份覆盖。TechPackSaveReq.craft 是 null = 不动 */
@Data
public class CraftForm {
    /** 尺寸表，整张覆盖，最多 60 行（超了 1000，和别的尺寸表规则一起查）；数组顺序就是排的顺序 */
    @Valid
    private List<SizeChartRowForm> sizeChart;
    /** 只发本款填的、本款改过的段；用标准的不发 */
    @Valid
    @Size(max = 11, message = "工艺说明一共 11 段")
    private List<CraftTextForm> texts;
    /** 包装方式，字典 packing_mode 的值；null = 没选 */
    private String packingMode;
}
