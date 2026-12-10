package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.module.techpack.dto.CraftContentVO;
import com.lingmao.scm.module.techpack.dto.CraftTextVO;
import com.lingmao.scm.module.techpack.dto.PublishProblem;
import com.lingmao.scm.module.techpack.dto.SizeChartRowVO;
import com.lingmao.scm.module.techpack.entity.CraftSection;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 工艺单的生效前提醒（RFC 033 §3.4，docs/api/01 §3.7）：都是 blocking = false，只在生效前检查里出，不拦生效。
 * <ul>
 *   <li>尺寸表是空的（一个部位都没有）</li>
 *   <li>XL 能下单（款式上有启用的 SKU、颜色也启用），但尺寸表这一码整列空着</li>
 *   <li>XL 还有 N 个部位没填（填了一部分，"/" 算填了）</li>
 *   <li>部位工艺细则没写</li>
 * </ul>
 */
final class CraftChecks {

    /** "还有 N 个部位没填"后面最多列几个名字 */
    static final int MAX_NAMES = 5;

    private CraftChecks() {
    }

    /**
     * @param craft     这一版的工艺单（详情里的那份）
     * @param sizes     尺码组的码，按顺序
     * @param orderable 能下单的码：款式上有启用的 SKU、颜色也启用
     */
    static List<PublishProblem> check(CraftContentVO craft, List<String> sizes, Collection<String> orderable) {
        List<PublishProblem> out = new ArrayList<>();
        List<SizeChartRowVO> rows = craft.getSizeChart();
        if (rows.isEmpty()) {
            out.add(PublishProblem.sizeChart(null, "尺寸表是空的"));
        } else {
            for (String size : sizes) {
                List<String> missing = rows.stream().filter(r -> !r.getValues().containsKey(size)).map(SizeChartRowVO::getPart).toList();
                if (missing.size() == rows.size()) {
                    if (orderable.contains(size)) {
                        out.add(PublishProblem.sizeChart(size, size + " 能下单，但尺寸表没填，导出时不会有 " + size));
                    }
                } else if (!missing.isEmpty()) {
                    String names = String.join("、", missing.subList(0, Math.min(MAX_NAMES, missing.size())))
                            + (missing.size() > MAX_NAMES ? " 等" : "");
                    out.add(PublishProblem.sizeChart(size, size + " 还有 " + missing.size() + " 个部位没填：" + names));
                }
            }
        }
        boolean detail = craft.getTexts().stream().filter(t -> CraftSection.DETAIL.name().equals(t.getSection()))
                .map(CraftTextVO::getContent).anyMatch(c -> c != null && !c.isBlank());
        if (!detail) {
            out.add(PublishProblem.craftText(CraftSection.DETAIL.name(), "部位工艺细则没写"));
        }
        return out;
    }
}
