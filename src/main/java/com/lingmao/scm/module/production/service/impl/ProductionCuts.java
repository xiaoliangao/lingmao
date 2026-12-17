package com.lingmao.scm.module.production.service.impl;

import com.lingmao.scm.common.auth.CallerScope;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.production.dto.CutQtyReq;
import com.lingmao.scm.module.production.dto.CutReportItem;
import com.lingmao.scm.module.production.entity.ProductionOrder;
import com.lingmao.scm.module.production.entity.ProductionOrderItem;
import com.lingmao.scm.module.production.mapper.ProductionNodeMapper;
import com.lingmao.scm.module.production.mapper.ProductionOrderItemMapper;
import com.lingmao.scm.module.style.dto.StyleOrderInfo;
import com.lingmao.scm.module.style.service.StyleService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 两种裁床数入口共用的行校验、快照和节点合计。调用方先锁需求订单和生产单。 */
@Component
@RequiredArgsConstructor
class ProductionCuts {
    private final ProductionOrderItemMapper itemMapper;
    private final ProductionNodeMapper nodeMapper;
    private final StyleService styleService;

    record Result(List<CutReportItem> snapshot, List<String> changes, int total) {}

    Result write(ProductionOrder p, List<CutQtyReq.Item> items) {
        Map<Long, ProductionOrderItem> lines = itemMapper.selectByOrder(p.getId()).stream()
                .collect(Collectors.toMap(ProductionOrderItem::getId, Function.identity()));
        if (items.isEmpty()) return finish(p, lines.values(), List.of(), List.of());
        StyleOrderInfo style = styleService.orderInfos(List.of(p.getStyleId())).get(p.getStyleId());
        Set<Long> seen = new HashSet<>();
        List<String> changed = new ArrayList<>();
        boolean factory = CallerScope.factoryId() != null;
        Map<Long, StyleOrderInfo.Sku> skus = style.skus().stream().collect(Collectors.toMap(StyleOrderInfo.Sku::id, Function.identity()));
        Map<Long, StyleOrderInfo.Color> colors = style.colors().stream().collect(Collectors.toMap(StyleOrderInfo.Color::id, Function.identity()));
        List<CutReportItem> snapshot = new ArrayList<>();
        for (CutQtyReq.Item r : items) {
            ProductionOrderItem line = lines.get(r.getPrdOrderItemId());
            if (line == null || !seen.add(r.getPrdOrderItemId())) {
                throw new BizException(400, "明细和这张单对不上，请刷新后再登记");
            }
            Integer cut = r.getCutQty();
            StyleOrderInfo.Sku k = skus.get(line.getStyleSkuId());
            String sku = k.code();
            StyleOrderInfo.Color color = colors.get(k.colorId());
            snapshot.add(new CutReportItem(sku, color == null ? null : color.name(), k.sizeCode(), cut));
            if (Objects.equals(cut, line.getCutQty())) {
                continue;
            }
            if (factory && cut != null && cut == 0) {
                throw new BizException(400, "实裁数不能填 0：没裁的空着，整个颜色尺码不做了找跟单改单");
            }
            if (cut != null && cut > ProductionRules.maxPieces(line.getQty())) {
                throw new BizException(400, sku + "：裁床数最多 " + ProductionRules.maxPieces(line.getQty()) + "（件数 " + line.getQty() + " 的 105%）");
            }
            if (cut == null && ProductionRules.good(line) > ProductionRules.maxPieces(line.getQty())) {
                throw new BizException(400, sku + "：已经回了良品 " + ProductionRules.good(line)
                        + " 件，清掉裁床数后按件数 " + line.getQty() + " 最多回 "
                        + ProductionRules.maxPieces(line.getQty()) + " 件，不能清掉");
            }
            int least = ProductionRules.minCut(ProductionRules.good(line));
            if (cut != null && cut < least) {
                throw new BizException(400, sku + "：已经回了良品 " + ProductionRules.good(line) + " 件，裁床数不能少于 " + least);
            }
            itemMapper.updateCut(line.getId(), cut);
            changed.add(sku + " " + cutText(line.getCutQty()) + " → " + cutText(cut));
            line.setCutQty(cut);
        }
        return finish(p, lines.values(), snapshot, changed);
    }

    private Result finish(ProductionOrder order, Collection<ProductionOrderItem> lines, List<CutReportItem> snapshot, List<String> changed) {
        long sum = lines.stream().map(ProductionOrderItem::getCutQty).filter(Objects::nonNull).mapToLong(Integer::longValue).sum();
        if (sum > Integer.MAX_VALUE) throw new BizException(400, "裁床数合计超出件数上限");
        nodeMapper.setCutTotal(order.getId(), (int) sum);
        return new Result(snapshot, changed, (int) sum);
    }

    private static String cutText(Integer cut) {
        return cut == null ? "未登记" : String.valueOf(cut);
    }
}
