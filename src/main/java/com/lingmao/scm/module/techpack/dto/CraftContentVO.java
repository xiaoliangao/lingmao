package com.lingmao.scm.module.techpack.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

/** 资料包详情里的工艺单（前端 CraftContent，docs/api/01 §3.17.1） */
@Data
public class CraftContentVO {
    /** 尺寸表，按排的顺序 */
    private List<SizeChartRowVO> sizeChart;
    /** 工艺说明：11 段都给，按 CraftSection 的顺序；没写的 content 是 "" */
    private List<CraftTextVO> texts;
    /** 包装方式，字典 packing_mode 的值；没选是 null */
    private String packingMode;
    /** 用的公司标准是哪天改的（草稿是现在的，生效版是生效时的）；没设过公司标准、V80 以前生效的是 null */
    @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ssXXX", timezone = "Asia/Shanghai")
    private OffsetDateTime standardTime;
}
