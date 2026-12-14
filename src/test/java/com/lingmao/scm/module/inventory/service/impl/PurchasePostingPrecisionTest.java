package com.lingmao.scm.module.inventory.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.basic.dto.MaterialSkuBrief;
import com.lingmao.scm.module.basic.service.MaterialService;
import com.lingmao.scm.module.inventory.dto.PurchasePostingBasis;
import com.lingmao.scm.module.inventory.dto.PurchasePostingHistory;
import com.lingmao.scm.module.inventory.entity.InvDoc;
import com.lingmao.scm.module.inventory.entity.InvDocItem;
import com.lingmao.scm.module.inventory.entity.InvDocType;
import com.lingmao.scm.module.inventory.entity.StockLog;
import com.lingmao.scm.module.inventory.mapper.InvDocItemMapper;
import com.lingmao.scm.module.inventory.mapper.StockLogMapper;
import com.lingmao.scm.module.inventory.mapper.StockMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PurchasePostingPrecisionTest {
    private final StockLogMapper logs = mock(StockLogMapper.class);
    private final InvDocItemMapper items = mock(InvDocItemMapper.class);
    private final StockMapper stocks = mock(StockMapper.class);
    private final MaterialService materials = mock(MaterialService.class);
    private final StockLedger ledger = new StockLedger(stocks, logs, materials, null, null);
    private final List<StockLog> events = new ArrayList<>();
    private final List<PurchasePostingHistory> active = new ArrayList<>();
    private final BigDecimal qty = new BigDecimal("1.5");
    private BigDecimal balance = BigDecimal.ZERO;
    private BigDecimal net = BigDecimal.ZERO;

    private record Receipt(InvDoc doc, InvDocItem item, StockLog original) { }

    PurchasePostingPrecisionTest() {
        MaterialSkuBrief sku = new MaterialSkuBrief();
        sku.setStockUnit("米");
        when(materials.skuBriefs(any())).thenReturn(Map.of(55L, sku));
        when(items.applyPurchasePrecision(any())).thenReturn(1);
        when(logs.purchaseHistory(anyLong(), any())).thenReturn(active);
        when(stocks.add(anyLong(), anyLong(), any(), anyLong(), anyLong(), any()))
                .thenAnswer(c -> balance = balance.add(c.getArgument(5)));
        when(stocks.deduct(anyLong(), anyLong(), any(), anyLong(), anyLong(), any()))
                .thenAnswer(c -> balance = balance.add(c.getArgument(5)));
        when(logs.insert(any(StockLog.class))).thenAnswer(c -> {
            StockLog event = c.getArgument(0);
            event.setId(events.size() + 1L);
            events.add(event);
            return 1;
        });
    }

    @Test
    void reverseReturnBeforeSecondReceiptThenClearBoth() {
        Receipt a = post("入A", false, "0.9144", "10.15");
        Receipt b = post("入B", false, "0.9144", "10.15");
        Receipt returned = post("退C", true, "0.9144", "10.15");
        assertThat(a.original.getChangeQty()).isEqualByComparingTo("1.372");
        assertThat(b.original.getChangeQty()).isEqualByComparingTo("1.371");
        assertThat(b.original.getAmount()).isEqualByComparingTo("15.22");
        assertThatThrownBy(() -> reverse(b)).isInstanceOf(BizException.class).hasMessageContaining("请先反审核退货单 退C");
        assertThat(events).hasSize(3);
        reverse(returned);
        reverse(b);
        assertThat(balance).isEqualByComparingTo("1.372");
        reverse(a);
        assertThat(balance).isZero();
        assertThat(events).hasSize(6);
        assertThat(events.stream().map(StockLog::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add)).isZero();
    }

    @Test
    void moneyAloneCanRequireLaterReceiptFirst() {
        Receipt a = post("入A", false, "1", "10.15");
        post("入B", false, "1", "10.15");
        assertThatThrownBy(() -> reverse(a)).hasMessageContaining("请先反审核入库单 入B");
    }

    @Test
    void stockAloneCanRequireLaterReceiptFirst() {
        Receipt a = post("入A", false, "0.9144", "10");
        post("入B", false, "0.9144", "10");
        assertThatThrownBy(() -> reverse(a)).hasMessageContaining("请先反审核入库单 入B");
    }

    @Test
    void exactAmountsAllowOutOfOrderReversal() {
        post("入A", false, "1", "10");
        Receipt b = post("入B", false, "1", "10");
        post("退C", true, "1", "10");
        reverse(b);
        assertThat(balance).isZero();
        assertThat(events.getLast().getReversalOfLogId()).isEqualTo(b.original.getId());
        assertThat(events.stream().map(StockLog::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add)).isZero();
    }

    private Receipt post(String no, boolean returned, String factor, String price) {
        InvDoc doc = new InvDoc();
        doc.setId(events.size() + 1L);
        doc.setNo(no);
        doc.setSourceId(22L);
        doc.setDocType(returned ? InvDocType.PURCHASE_RETURN : InvDocType.PURCHASE_IN);
        if (returned) doc.setFromWarehouseId(1L);
        else doc.setToWarehouseId(1L);
        InvDocItem item = new InvDocItem();
        item.setId(doc.getId());
        item.setSeq(1);
        item.setMaterialSkuId(55L);
        item.setSourceItemId(33L);
        item.setPurchaseQty(qty);
        item.setConversionFactor(new BigDecimal(factor));
        item.setPurchasePrice(new BigDecimal(price));
        net = net.add(returned ? qty.negate() : qty);
        PurchasePostingPrecision.allocate(doc, List.of(item), basis(item, net), logs, items);
        ledger.post(InvDocServiceImpl.posting(doc, List.of(item)));
        StockLog event = events.getLast();
        active.add(new PurchasePostingHistory(33L, 55L, event.getChangeType().name(), qty,
                item.getConversionFactor(), item.getPurchasePrice(), event.getChangeQty(), event.getAmount(),
                event.getPurchaseRoundingVersion(), doc.getId(), no));
        return new Receipt(doc, item, event);
    }

    private void reverse(Receipt r) {
        BigDecimal remaining = net.subtract(r.doc.getDocType() == InvDocType.PURCHASE_IN ? qty : qty.negate());
        PurchasePostingPrecision.checkReversal(r.doc, List.of(r.item), basis(r.item, remaining), logs);
        when(logs.reversibleOf(r.doc.getId(), null)).thenReturn(List.of(r.original));
        ledger.post(InvDocServiceImpl.posting(r.doc, List.of(r.item)).reversed());
        active.removeIf(event -> r.doc.getId() == event.docId());
        net = remaining;
    }

    private Map<Long, PurchasePostingBasis> basis(InvDocItem item, BigDecimal remaining) {
        return Map.of(33L, new PurchasePostingBasis(55L, item.getConversionFactor(), item.getPurchasePrice(), remaining));
    }
}
