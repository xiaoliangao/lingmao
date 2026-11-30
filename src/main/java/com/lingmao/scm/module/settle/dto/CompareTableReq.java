package com.lingmao.scm.module.settle.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 用核对过的识别结果比对（RFC 022 §4）：表和 Excel 一样认表头、跳过合计行，比对规则同上传 Excel（RFC 019 §5.3）
 *
 * @param version 对账单的版本号
 * @param taskId  识别的 id（recognize 返回的）
 * @param rows    人核对、改过的表：第一行是表头，格子是原文
 */
public record CompareTableReq(
        @NotNull(message = "缺少版本号") Integer version,
        @NotNull(message = "缺少识别 id") Long taskId,
        @NotEmpty(message = "表是空的") @Size(max = 2000, message = "最多 2000 行")
        List<@NotNull(message = "表里有一行是空的") @Size(max = 40, message = "一行最多 40 格") List<@Size(max = 500, message = "一个格子最多 500 个字") String>> rows) {
}
