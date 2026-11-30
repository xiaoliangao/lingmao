package com.lingmao.scm.module.dev.dto;

import com.lingmao.scm.module.biz.dto.AttachmentReq;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** 新建、修改样衣（整体覆盖：没传的清空）。图片只在新建时收，之后在详情页换 */
@Data
public class SampleSaveReq {
    @NotBlank(message = "名称不能为空")
    @Size(max = 100, message = "名称最长 100 个字")
    private String name;
    /** 字典 brand 的值 */
    @NotBlank(message = "请选品牌")
    private String brand;
    /** 品类，选启用的叶子 */
    @NotNull(message = "请选品类")
    private Long categoryId;
    @NotNull(message = "请选年份")
    @Min(value = 2000, message = "年份不对")
    @Max(value = 2099, message = "年份不对")
    private Integer year;
    /** 字典 season 的值 */
    @NotBlank(message = "请选季节")
    private String season;
    /** 字典 wave 的值 */
    private String wave;
    private Long designerId;
    private Long patternMakerId;
    /** 字典 style_source 的值，不传是 OWN 自主开发 */
    private String source;
    private Long sizeGroupId;
    /** 打样工厂（供应商，待准入的也能选） */
    private Long sampleFactoryId;
    @Size(max = 255, message = "面料说明最长 255 个字")
    private String fabricDesc;
    private LocalDate sampleDate;
    @Size(max = 500, message = "备注最长 500 个字")
    private String remark;
    /** 颜色，按选的顺序；整组替换 */
    private List<Long> colorIds = new ArrayList<>();
    /** 只在新建时用 */
    private List<@Valid AttachmentReq> images = new ArrayList<>();
    /** 修改时带上打开时的版本号，对不上 1002 */
    private Integer version;
}
