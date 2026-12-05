package com.lingmao.scm.module.techpack.dto;

/**
 * 基础资料中的 BOM 部位，含停用项。
 * @param value 存储值，创建后不能改
 * @param label 显示名称
 * @param sort 排序，越小越靠前
 * @param status 1 启用，0 停用
 * @param builtin 是否内置项
 */
public record BomPartVO(String value, String label, Integer sort, Integer status, Boolean builtin) { }
