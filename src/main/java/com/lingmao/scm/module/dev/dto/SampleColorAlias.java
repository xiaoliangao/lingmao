package com.lingmao.scm.module.dev.dto;

/**
 * 样衣上给基础颜色起过的名字（RFC 024 §9）：选颜色时按这些名字也能搜到对应的基础颜色。
 *
 * @param colorId 基础资料的颜色 id
 * @param name    某个样衣上的叫法
 */
public record SampleColorAlias(Long colorId, String name) {}
