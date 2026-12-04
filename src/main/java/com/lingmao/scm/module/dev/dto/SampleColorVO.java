package com.lingmao.scm.module.dev.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** 样衣的一个颜色；status 是颜色档案的启用状态（1 启用 0 停用），停用的转款时不带 */
public record SampleColorVO(@JsonIgnore Long sampleId, Long colorId, String code, String name, Integer status,
                            String customName, String baseName, String hex) {
}
