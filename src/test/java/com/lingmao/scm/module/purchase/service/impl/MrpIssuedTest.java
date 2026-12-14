package com.lingmao.scm.module.purchase.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.purchase.entity.MrpBlock;
import com.lingmao.scm.module.purchase.entity.MrpCalcItem;
import com.lingmao.scm.module.purchase.mapper.MrpCalcItemMapper;
import com.lingmao.scm.module.purchase.mapper.MrpCalcMapper;
import com.lingmao.scm.module.purchase.service.MrpService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MrpIssuedTest {
    @Mock private MrpCalcMapper calcs;
    @Mock private MrpCalcItemMapper items;
    @InjectMocks private MrpServiceImpl service;

    @Test
    void readsAllMembersAndTotalsOnlyAfterLock() {
        when(calcs.lockConfirmedForOrder(1L)).thenReturn(List.of(7L));
        when(calcs.selectOrderCalcs(List.of(1L))).thenReturn(List.of(
                new MrpCalcMapper.OrderCalc(1L, 7L, "SL7", "CONFIRMED", null, null)));
        when(calcs.selectCalcOrders(Set.of(7L))).thenReturn(List.of(
                new MrpCalcMapper.CalcOrder(7L, 1L, "订单甲", null, 1L, null, null, null, null),
                new MrpCalcMapper.CalcOrder(7L, 2L, "订单乙", null, 1L, null, null, null, null)));
        MrpCalcItem row = new MrpCalcItem();
        row.setCalcId(7L);
        row.setId(8L);
        row.setBlock(MrpBlock.PURCHASE);
        row.setMaterialSkuId(9L);
        row.setIssuedQty(new BigDecimal("30"));
        when(items.selectByCalcs(Set.of(7L))).thenReturn(List.of(row));

        service.syncIssued(1L, orders -> {
            verify(calcs).lockConfirmedForOrder(1L);
            assertThat(orders).containsExactlyInAnyOrder(1L, 2L);
            return new MrpService.Issued(Map.of(1L, Map.of(9L, new BigDecimal("30")),
                    2L, Map.of(9L, new BigDecimal("20"))), Set.of());
        });

        verify(items).updateIssued(8L, new BigDecimal("50.000"));
    }

    @Test
    void replacementDuringLockWaitRequiresRetry() {
        when(calcs.lockConfirmedForOrder(1L)).thenReturn(List.of(7L));
        when(calcs.selectOrderCalcs(List.of(1L))).thenReturn(List.of(
                new MrpCalcMapper.OrderCalc(1L, 8L, "SL8", "CONFIRMED", null, null)));
        assertThatThrownBy(() -> service.syncIssued(1L, orders -> {
            throw new AssertionError("不能汇总未加锁的新单");
        })).isInstanceOf(BizException.class).hasMessageContaining("刷新");
        verifyNoInteractions(items);
    }
}
