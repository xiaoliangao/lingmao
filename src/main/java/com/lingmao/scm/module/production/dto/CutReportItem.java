package com.lingmao.scm.module.production.dto;

/** 报裁剪时这行 SKU、颜色、尺码的快照，cutQty 为空表示本次清空。 */
public record CutReportItem(String skuCode, String colorName, String sizeCode, Integer cutQty) {}
