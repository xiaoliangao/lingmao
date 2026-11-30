package com.lingmao.scm.module.contract.dto;

import com.lingmao.scm.module.contract.entity.ContractKind;

/**
 * 模板里能写的一个占位符（模板页列的那张表）。
 *
 * @param name  写成 {{name}}
 * @param group 类别
 * @param note  说明
 * @param only  只有这种合同能用；null = 两种都能用
 */
public record PlaceholderVO(String name, String group, String note, ContractKind only) {
}
