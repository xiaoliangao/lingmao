package com.lingmao.scm.module.basic.dto;

import com.lingmao.scm.module.basic.entity.Color;

/**
 * 颜色下拉、最近用色的一项（只有启用的）。
 * @param id 颜色 id
 * @param code 颜色编码
 * @param name 颜色名称
 * @param hex 色块，#RRGGBB；未设置时为空
 */
public record ColorOption(Long id, String code, String name, String hex) {

    public static ColorOption from(Color color) {
        return new ColorOption(color.getId(), color.getCode(), color.getName(), color.getHex());
    }
}
