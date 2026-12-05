package com.lingmao.scm.module.style.dto;

import com.lingmao.scm.module.biz.dto.AttachmentReq;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.ArrayList;
import java.util.List;

/**
 * 新建款式：款式自己的列 + 款号怎么来 + 第一批颜色、款色图和 SKU 的初始价格（RFC 023 §12–14）。
 * 带了颜色的，建款时就按 颜色 × 尺码组 生成 SKU（和原型一样，建完就能看到 SKU）
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class StyleCreateReq extends StyleSaveReq {

    /** 款号怎么来 */
    public enum CodeMode {
        /** 大类 + yyMMdd + 设计师编号 + 2 位流水，保存时才取号（RFC 005 §3.1） */
        AUTO,
        /** 手填：转大写，3-20 位字母、数字、横杠（RFC 005 §3.2） */
        MANUAL
    }

    @NotNull(message = "请选择款号是自动编号还是手填")
    private CodeMode codeMode;

    /** 手填的款号；自动编号时不看 */
    @Size(max = 32, message = "款号最长 32 位")
    private String code;

    /** 按显示顺序排列的颜色和每色可选的一张图片；启用款式前补齐启用颜色的图片。 */
    @Size(max = 100, message = "一次最多选 100 个颜色")
    private List<@NotNull(message = "请选择颜色") @Valid StyleColorInput> colors = new ArrayList<>();

    /**
     * 款式的"其他图片"（背面、细节图）：新建页不传（空数组），复制成新款带原款的、样衣转款带样衣的（RFC 023 §12、PRD §6.3）。
     * 主图来自颜色的图，不看这里。
     */
    @Size(max = 20, message = "其他图片最多 20 张")
    private List<@NotNull(message = "图片不能为空") @Valid AttachmentReq> images = new ArrayList<>();

    /** 新建时生成的每个 SKU 使用这组价格。 */
    @Valid
    private SkuPrices prices;
}
