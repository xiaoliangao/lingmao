package com.lingmao.scm.module.techpack.dto;

import java.util.Map;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 人核对的表，以及按行号（从 1 起）选定的物料。 */
public record BomImportTableReq(
        @NotNull(message = "缺少识别 id") Long taskId,
        @NotEmpty(message = "表是空的") @Size(max = 2000, message = "最多 2000 行")
        List<@NotNull(message = "表里有一行是空的") @Size(max = 40, message = "一行最多 40 格") List<@Size(max = 500, message = "一个格子最多 500 个字") String>> rows,
        Map<Integer, Long> picks) {
}
