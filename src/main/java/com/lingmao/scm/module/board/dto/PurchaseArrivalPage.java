package com.lingmao.scm.module.board.dto;

import java.math.BigDecimal;
import java.util.List;

/** 筛选范围内按采购单位汇总，不受分页影响。 */
public record PurchaseArrivalPage(List<PurchaseArrivalRow> list, long total, List<Sum> sums) {
    public record Sum(String unit, BigDecimal qty, BigDecimal inQty, BigDecimal pendingQty) {}
}
