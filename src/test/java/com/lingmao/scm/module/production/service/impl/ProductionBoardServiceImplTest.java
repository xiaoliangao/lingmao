package com.lingmao.scm.module.production.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.lingmao.scm.module.production.dto.BoardQuery;
import com.lingmao.scm.module.production.dto.ProductionQuery;
import com.lingmao.scm.module.production.dto.ProductionRowVO;
import com.lingmao.scm.module.production.mapper.ProductionOrderMapper;
import com.lingmao.scm.module.supplier.service.SupplierService;
import com.lingmao.scm.module.system.service.DictDataService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductionBoardServiceImplTest {
    @Mock private ProductionOrderMapper mapper;
    @Mock private ProductionSupport support;
    @Mock private SupplierService supplierService;
    @Mock private DictDataService dictDataService;
    @InjectMocks private ProductionBoardServiceImpl service;

    @Test
    void keyword_reachesOrdersCardsReturnedQuantityAndFactoryLoads() {
        when(support.today()).thenReturn(LocalDate.of(2026, 12, 5));
        when(mapper.selectRowPage(any(), any(), isNull(), any(), any(), any())).thenReturn(new Page<ProductionRowVO>());
        when(mapper.selectCards(any(), any(), any(), any())).thenReturn(new ProductionOrderMapper.CardRow(0, 0, 0, 0, 0, 0, 0, 0));
        when(mapper.selectFactoryLoads(any(), any(), any(), any(), any())).thenReturn(List.of());
        when(supplierService.categories(List.of())).thenReturn(Map.of());
        when(dictDataService.listByType("supplier_category")).thenReturn(List.of());
        BoardQuery query = new BoardQuery(); query.setKeyword("款号 A1");

        service.orders(query);
        service.cards(query);
        service.factories(query);

        ArgumentCaptor<ProductionQuery> passed = ArgumentCaptor.forClass(ProductionQuery.class);
        verify(mapper).selectRowPage(any(), passed.capture(), isNull(), any(), any(), any());
        verify(mapper).selectCards(passed.capture(), any(), any(), any());
        verify(mapper).selectReturnedQty(passed.capture(), any(), any(), any());
        verify(mapper).selectFactoryLoads(passed.capture(), any(), any(), any(), any());
        assertThat(passed.getAllValues()).extracting(ProductionQuery::getKeyword).containsOnly("款号 A1");
    }
}
