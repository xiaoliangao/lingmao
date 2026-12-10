package com.lingmao.scm.module.techpack.entity;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 工艺说明的一段（tp_craft_text）。草稿里只存本款填的、本款改过的段（standard = false）；生效时把用公司标准的段也存进来（standard = true），
 * 以后公司标准再改，生效过的版本不变。主键是 (tech_pack_id, section)，读写走 CraftTextMapper 的 SQL
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CraftText {

    private Long techPackId;

    /** CraftSection 的名字 */
    private String section;

    private String content;

    /** 列名 is_standard */
    private Boolean standard;
}
