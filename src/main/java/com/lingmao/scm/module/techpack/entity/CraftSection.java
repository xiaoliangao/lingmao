package com.lingmao.scm.module.techpack.entity;

import lombok.Getter;

import java.util.Arrays;
import java.util.Optional;

/**
 * 工艺说明的段落（tp_craft_text.section，前端 CRAFT_SECTIONS，RFC 033 §2）。顺序就是页面上、导出时的顺序。
 * own = 本款填的，没有公司标准（部位工艺细则、洗唛位置、包装说明）；其余默认用公司标准，这一款不一样才改。
 * 包装方式不在这里（tp_tech_pack.packing_mode，字典 packing_mode）
 */
@Getter
public enum CraftSection {
    CUT("裁剪要求", false),
    SEW("缝制要求", false),
    DETAIL("部位工艺细则", true),
    QUALITY("做工品质", false),
    BUTTON("锁钉要求", false),
    PRESS("整烫说明", false),
    LABEL("缝制唛", false),
    LABEL_POS("洗唛位置", true),
    HEAT_LABEL("烫标", false),
    PACK_NOTE("包装说明", true),
    NOTE("注意", false);

    private final String label;
    private final boolean own;

    CraftSection(String label, boolean own) {
        this.label = label;
        this.own = own;
    }

    /** 有公司标准的段 */
    public boolean hasStandard() {
        return !own;
    }

    public static Optional<CraftSection> of(String name) {
        return Arrays.stream(values()).filter(s -> s.name().equals(name)).findFirst();
    }
}
