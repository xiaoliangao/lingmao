package com.lingmao.scm.module.techpack.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 工艺说明的一段（前端 CraftText） */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CraftTextVO {
    /** 段：CUT 裁剪要求、SEW 缝制要求、DETAIL 部位工艺细则、QUALITY 做工品质、BUTTON 锁钉要求、PRESS 整烫说明、LABEL 缝制唛、LABEL_POS 洗唛位置、HEAT_LABEL 烫标、PACK_NOTE 包装说明、NOTE 注意 */
    private String section;
    /** 文字；standard = true 时是公司标准的字（草稿给现在的，生效版给生效时存下的） */
    private String content;
    /** true：这一款用公司标准；false：本款填的、本款改过的（DETAIL、LABEL_POS、PACK_NOTE 总是 false） */
    private boolean standard;
}
