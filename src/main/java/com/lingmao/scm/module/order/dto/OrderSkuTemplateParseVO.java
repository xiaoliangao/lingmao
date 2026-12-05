package com.lingmao.scm.module.order.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 订单 Excel 填数结果；只解析，不创建或修改订单。
 *
 * @param rows 对上启用款式、启用颜色和启用 SKU 的正数量行，按文件顺序返回；同一 SKU 出现多次时后行覆盖前行
 * @param errors 未填入的行及原因；数量空或 0 的行跳过，不记问题
 */
public record OrderSkuTemplateParseVO(List<Row> rows, List<Error> errors) {

    /**
     * 一行填数。
     *
     * @param styleId 款式 id；表单缺少这个款时先用 style-options 加入，同单只能一条品类线
     * @param styleSkuId 款式 SKU id
     * @param qty 正整数件数
     * @param price 单价，最多四位小数；未填或没有 order:price:query 权限时为 null，表单保留旧值
     * @param lineDueDate 行交期，未填为 null，表单保留已有行交期
     */
    public record Row(long styleId, long styleSkuId, int qty, BigDecimal price, LocalDate lineDueDate) {}

    /**
     * 未填入的一行。
     *
     * @param row Excel 行号，从 1 起，表头问题为第 1 行
     * @param message 该行未填入的原因，含对应列名
     */
    public record Error(int row, String message) {}
}
