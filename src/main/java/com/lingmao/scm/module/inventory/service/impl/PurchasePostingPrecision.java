package com.lingmao.scm.module.inventory.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.exception.ErrorCodes;
import com.lingmao.scm.common.num.NumericLimits;
import com.lingmao.scm.module.inventory.dto.PurchasePostingBasis;
import com.lingmao.scm.module.inventory.dto.PurchasePostingHistory;
import com.lingmao.scm.module.inventory.entity.InvDoc;
import com.lingmao.scm.module.inventory.entity.InvDocItem;
import com.lingmao.scm.module.inventory.entity.InvDocType;
import com.lingmao.scm.module.inventory.mapper.InvDocItemMapper;
import com.lingmao.scm.module.inventory.mapper.StockLogMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 已持有库存单头和采购来源单锁，尚未获取库存余额锁。每次以累计净量为目标，差额落当前行；
 * 原事件永不更新，反审核由 StockLedger 逐笔复制原值冲销，重审产生新事件。
 */
final class PurchasePostingPrecision {
    private PurchasePostingPrecision() { }

    static void allocate(InvDoc document, List<InvDocItem> lines, Map<Long, PurchasePostingBasis> basis,
                         StockLogMapper logs, InvDocItemMapper items) {
        if (lines.isEmpty() || lines.stream().anyMatch(line -> line.getSourceItemId() == null)) {
            throw changed("采购明细缺少来源，请重新载入来源单");
        }
        var groups = lines.stream().collect(Collectors.groupingBy(InvDocItem::getSourceItemId, TreeMap::new, Collectors.toList()));
        var history = logs.purchaseHistory(document.getSourceId(), groups.keySet()).stream()
                .collect(Collectors.groupingBy(PurchasePostingHistory::sourceItemId));
        int direction = document.getDocType() == InvDocType.PURCHASE_IN ? 1 : -1;
        for (var entry : groups.entrySet()) {
            PurchasePostingBasis frozen = basis.get(entry.getKey());
            if (frozen == null || frozen.conversionFactor() == null || frozen.conversionFactor().signum() <= 0
                    || frozen.purchasePrice() == null || frozen.purchasePrice().signum() < 0) {
                throw changed("来源换算系数或采购价不完整，请核对来源单");
            }
            List<InvDocItem> current = entry.getValue().stream().sorted(Comparator.comparing(InvDocItem::getSeq)
                    .thenComparing(InvDocItem::getId)).toList();
            for (InvDocItem line : current) {
                if (line.getMaterialSkuId() != frozen.materialSkuId() || !same(line.getConversionFactor(), frozen.conversionFactor())
                        || !same(line.getPurchasePrice(), frozen.purchasePrice())) {
                    throw changed("草稿的冻结换算系数或采购价与来源不一致，请重新载入来源后再审核");
                }
                if (line.getPurchaseQty() == null || line.getPurchaseQty().signum() <= 0) {
                    throw new BizException(400, "采购单位数量必须大于零");
                }
            }
            BigDecimal netPurchase = BigDecimal.ZERO;
            BigDecimal netStock = BigDecimal.ZERO;
            BigDecimal netAmount = BigDecimal.ZERO;
            for (PurchasePostingHistory previous : history.getOrDefault(entry.getKey(), List.of())) {
                if (!Objects.equals(previous.roundingVersion(), 1) || previous.materialSkuId() != frozen.materialSkuId()
                        || !same(previous.conversionFactor(), frozen.conversionFactor())
                        || !same(previous.purchasePrice(), frozen.purchasePrice())
                        || previous.purchaseQty() == null || previous.quantity() == null || previous.amount() == null) {
                    throw changed("来源已有流水缺少一致的冻结换算快照，请先核对并办理调整，不能自动改写历史账");
                }
                int sign = "PURCHASE_IN".equals(previous.changeType()) ? 1 : -1;
                if (previous.purchaseQty().signum() <= 0 || previous.quantity().signum() != sign
                        || previous.amount().signum() * sign < 0) {
                    throw changed("来源历史流水数量或金额方向不一致，请先核对调整");
                }
                netPurchase = netPurchase.add(previous.purchaseQty().multiply(BigDecimal.valueOf(sign)));
                netStock = netStock.add(previous.quantity());
                netAmount = netAmount.add(previous.amount());
            }
            BigDecimal thisPurchase = current.stream().map(InvDocItem::getPurchaseQty).reduce(BigDecimal.ZERO, BigDecimal::add)
                    .multiply(BigDecimal.valueOf(direction));
            if (netPurchase.signum() < 0 || netStock.signum() < 0 || netAmount.signum() < 0
                    || !same(netPurchase.add(thisPurchase), frozen.netPurchaseQty())) {
                throw changed("来源累计数与未冲销库存流水不一致，请先核对并办理调整");
            }
            for (InvDocItem line : current) {
                BigDecimal nextPurchase = netPurchase.add(line.getPurchaseQty().multiply(BigDecimal.valueOf(direction)));
                BigDecimal nextStock = stockTarget(nextPurchase, frozen);
                BigDecimal nextAmount = amountTarget(nextPurchase, frozen);
                BigDecimal stockDelta = nextStock.subtract(netStock).multiply(BigDecimal.valueOf(direction));
                BigDecimal amountDelta = nextAmount.subtract(netAmount).multiply(BigDecimal.valueOf(direction));
                if (nextPurchase.signum() < 0 || stockDelta.signum() <= 0 || amountDelta.signum() < 0) {
                    throw changed("本批换算尾差会使明细数量或金额反向，请合并小批数量或先核对调整");
                }
                line.setQty(NumericLimits.quantity(stockDelta, "第 " + line.getSeq() + " 行分批换算："));
                line.setAmount(NumericLimits.amount(amountDelta, "第 " + line.getSeq() + " 行分批计价："));
                line.setPrice(NumericLimits.price(frozen.purchasePrice().divide(frozen.conversionFactor(), 4, RoundingMode.HALF_UP), "分批换算："));
                if (items.applyPurchasePrecision(line) != 1) throw changed("采购入库明细已变化，请刷新后重试");
                netPurchase = nextPurchase;
                netStock = nextStock;
                netAmount = nextAmount;
            }
        }
    }

    /** 采购单已锁，净量已扣掉本单。按原流水预演冲销，多个缸号一起算，不另补尾差。 */
    static void checkReversal(InvDoc document, List<InvDocItem> lines, Map<Long, PurchasePostingBasis> basis,
                              StockLogMapper logs) {
        var groups = lines.stream().collect(Collectors.groupingBy(InvDocItem::getSourceItemId, TreeMap::new, Collectors.toList()));
        var history = logs.purchaseHistory(document.getSourceId(), groups.keySet()).stream()
                .collect(Collectors.groupingBy(PurchasePostingHistory::sourceItemId));
        for (var entry : groups.entrySet()) {
            PurchasePostingBasis frozen = basis.get(entry.getKey());
            BigDecimal stock = BigDecimal.ZERO;
            BigDecimal amount = BigDecimal.ZERO;
            PurchasePostingHistory later = null;
            boolean seen = false;
            // 流水按过账顺序排列，最后一张未冲销的后续单先反审核。
            for (PurchasePostingHistory event : history.getOrDefault(entry.getKey(), List.of())) {
                if (event.docId() == document.getId()) {
                    seen = true;
                    continue;
                }
                if (event.amount() == null) {
                    throw changed("采购行的历史流水缺少金额，请先核对原单");
                }
                stock = stock.add(event.quantity());
                amount = amount.add(event.amount());
                if (seen) later = event;
            }
            if (!seen || frozen == null || frozen.conversionFactor() == null || frozen.purchasePrice() == null) {
                throw changed("找不到本次反审核对应的采购流水或换算信息，请核对原单");
            }
            if (!same(stock, stockTarget(frozen.netPurchaseQty(), frozen))
                    || !same(amount, amountTarget(frozen.netPurchaseQty(), frozen))) {
                String next = later == null ? "请先核对这条采购行的历史流水"
                        : "请先反审核" + ("PURCHASE_RETURN".equals(later.changeType()) ? "退货单 " : "入库单 ") + later.docNo();
                throw changed("第 " + entry.getValue().getFirst().getSeq() + " 行反审核后库存或金额会留尾差，" + next);
            }
        }
    }

    private static BigDecimal stockTarget(BigDecimal net, PurchasePostingBasis frozen) {
        return net.multiply(frozen.conversionFactor()).setScale(3, RoundingMode.HALF_UP);
    }

    private static BigDecimal amountTarget(BigDecimal net, PurchasePostingBasis frozen) {
        return net.multiply(frozen.purchasePrice()).setScale(2, RoundingMode.HALF_UP);
    }

    private static boolean same(BigDecimal a, BigDecimal b) { return a != null && b != null && a.compareTo(b) == 0; }
    private static BizException changed(String message) { return new BizException(ErrorCodes.STATE_CHANGED, message); }
}
