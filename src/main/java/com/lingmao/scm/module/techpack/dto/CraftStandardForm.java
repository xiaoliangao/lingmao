package com.lingmao.scm.module.techpack.dto;

import com.lingmao.scm.module.biz.dto.AttachmentReq;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/** 改工艺单的公司标准（PUT /api/craft-standard，前端 CraftStandardForm）：整份保存 */
@Data
public class CraftStandardForm {
    /** 有标准的段（CUT、SEW、QUALITY、BUTTON、PRESS、LABEL、HEAT_LABEL、NOTE），每段最多 4000 字；没发的段存成空 */
    @NotNull(message = "缺少各段文字")
    @Valid
    @Size(max = 11, message = "工艺说明一共 11 段")
    private List<CraftTextForm> texts;
    /** 标题格式，1–40 字：{yy} 款式年份后两位、{season} 季节的名字 */
    @NotBlank(message = "请填标题格式")
    @Size(max = 40, message = "标题格式最多 40 个字")
    private String titleFormat;
    /** logo（先传到 /api/files），只收图片；null = 不要 */
    @Valid
    private AttachmentReq logo;
    /** 测量方法参考文件，只收 xls、xlsx、pdf；null = 不要 */
    @Valid
    private AttachmentReq refMeasure;
    /** 用针与针距参考文件，只收 xls、xlsx、pdf；null = 不要 */
    @Valid
    private AttachmentReq refNeedle;
}
