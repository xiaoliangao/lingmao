package com.lingmao.scm.module.settle.service.impl;

import com.lingmao.scm.module.settle.dto.CompareResult.Ours;
import com.lingmao.scm.module.settle.dto.CompareResult.Outcome;
import com.lingmao.scm.module.settle.dto.CompareResult.Row;
import com.lingmao.scm.module.settle.dto.CompareResult.Their;
import com.lingmao.scm.module.settle.entity.StatementItem;
import com.lingmao.scm.module.settle.entity.StatementSourceType;
import com.lingmao.scm.module.settle.service.impl.TheirSheetReader.TheirRow;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;

/**
 * 对方的对账单和我方的对账单逐处比（RFC 019 §5.3）。两边都按单据合起来比：
 * 对方同一个单号的几行合成一张，我方同一张入库单、退货单的几行合成一张，回货单本来就是一行。
 * <ol>
 *   <li>全表先按我方单号、供应商送货单号精确配，再按采购单号、生产单号弱配</li>
 *   <li>日期前后 3 天内、数量一样的</li>
 *   <li>日期前后 3 天内、金额一样的</li>
 * </ol>
 * 回货有次品时，对方写的可能是含次品的金额，也可能是扣了次品的：哪个对上算哪个，扣了的那部分次品扣款就不再进"扣款合计"比。
 * 扣款两边各自合起来比一处。差 0.01 元以内算一致
 */
final class StatementComparer {

    static final BigDecimal AMOUNT_TOLERANCE = new BigDecimal("0.01");
    private static final BigDecimal QTY_TOLERANCE = new BigDecimal("0.001");
    private static final int DAY_WINDOW = 3;

    record Compared(List<Row> rows, BigDecimal theirGoods, BigDecimal theirDeduct, int theirRowCount) {
        BigDecimal theirTotal() {
            return theirGoods.subtract(theirDeduct);
        }
    }

    /** 我方的一张单据 */
    private static final class OurDoc {
        final StatementSourceType type;
        final long sourceId;
        final String no;
        final String deliveryNo;
        final String orderNo;
        final LocalDate date;
        final List<String> descriptions = new ArrayList<>();
        BigDecimal qty;
        BigDecimal amount = BigDecimal.ZERO;
        BigDecimal deduct = BigDecimal.ZERO;
        boolean used;

        OurDoc(StatementItem i) {
            type = i.getSourceType();
            sourceId = i.getSourceId();
            no = i.getSourceNo();
            deliveryNo = i.getDeliveryNo();
            orderNo = i.getOrderNo();
            date = i.getBizDate();
        }

        void add(StatementItem i) {
            if (i.getDescription() != null && !i.getDescription().isBlank()) {
                descriptions.add(i.getDescription());
            }
            if (i.getQty() != null) {
                qty = qty == null ? i.getQty() : qty.add(i.getQty());
            }
            amount = amount.add(nz(i.getAmount()));
            deduct = deduct.add(nz(i.getDeductAmount()));
        }

        String description() {
            if (descriptions.isEmpty()) {
                return null;
            }
            return descriptions.size() == 1 ? descriptions.getFirst() : descriptions.getFirst() + " 等 " + descriptions.size() + " 行";
        }

        BigDecimal net() {
            return amount.subtract(deduct);
        }
    }

    /** 对方的一张单据（同一个单号的几行）或没写单号的一行 */
    private static final class TheirDoc {
        final List<Integer> rowNos = new ArrayList<>();
        final List<String> hints = new ArrayList<>();
        final String no;
        final Set<String> orderNos = new HashSet<>();
        String orderNo;
        LocalDate date;
        final List<String> descriptions = new ArrayList<>();
        BigDecimal qty;
        BigDecimal amount = BigDecimal.ZERO;

        TheirDoc(String no) {
            this.no = no;
        }

        void add(TheirRow r, Set<String> ourOrderNos) {
            rowNos.add(r.rowNo());
            if (!blank(r.hint())) hints.add(r.hint());
            if (ourOrderNos.contains(norm(r.orderNo()))) orderNos.add(norm(r.orderNo()));
            if (ourOrderNos.contains(norm(r.no()))) orderNos.add(norm(r.no()));
            if (!blank(r.orderNo()) && (orderNo == null || r.orderNo().compareTo(orderNo) < 0)) {
                orderNo = r.orderNo();
            }
            if (r.date() != null && (date == null || r.date().isBefore(date))) {
                date = r.date();
            }
            if (!blank(r.description())) {
                descriptions.add(r.description());
            }
            if (r.qty() != null) {
                qty = qty == null ? r.qty() : qty.add(r.qty());
            }
            amount = amount.add(r.amount());
        }

        Their view() {
            String desc = descriptions.isEmpty() ? null
                    : descriptions.size() == 1 ? descriptions.getFirst() : descriptions.getFirst() + " 等 " + descriptions.size() + " 行";
            return new Their(rowNos.stream().sorted().toList(), blank(no) ? orderNo : no, date, desc, qty, amount, false);
        }
    }

    private StatementComparer() {
    }

    static Compared compare(List<TheirRow> theirRows, List<StatementItem> items) {
        // 我方：按单据合起来，扣款登记单独合计
        Map<String, OurDoc> ourMap = new LinkedHashMap<>();
        BigDecimal ourDeduct = BigDecimal.ZERO;
        for (StatementItem i : items) {
            if (i.getSourceType() == StatementSourceType.DEDUCTION) {
                ourDeduct = ourDeduct.add(nz(i.getDeductAmount()));
                continue;
            }
            ourMap.computeIfAbsent(i.getSourceType() + ":" + i.getSourceId(), k -> new OurDoc(i)).add(i);
        }
        List<OurDoc> ours = new ArrayList<>(ourMap.values());

        // 对方：有单号的按单号合起来，没单号的一行一张；扣款合计。
        // 对方写的是我方的采购单号、生产单号（不是哪张入库单、回货单的单号）时，一张订单分几次送货：按单号 + 日期分开，
        // 不然几次送货合成一张，只对上我方一张入库单（agy 复查 T-adeaba #7）
        Set<String> ourDocNos = new HashSet<>();
        Set<String> ourOrderNos = new HashSet<>();
        for (OurDoc o : ours) {
            ourDocNos.add(norm(o.no));
            ourDocNos.add(norm(o.deliveryNo));
            ourOrderNos.add(norm(o.orderNo));
        }
        ourDocNos.remove("");
        ourOrderNos.remove("");
        Map<String, TheirDoc> byNo = new LinkedHashMap<>();
        List<TheirDoc> theirs = new ArrayList<>();
        BigDecimal theirGoods = BigDecimal.ZERO;
        BigDecimal theirDeduct = BigDecimal.ZERO;
        List<Integer> deductRows = new ArrayList<>();
        List<String> deductHints = new ArrayList<>();
        for (TheirRow r : theirRows) {
            if (r.deduct()) {
                theirDeduct = theirDeduct.add(r.amount());
                deductRows.add(r.rowNo());
                if (!blank(r.hint())) deductHints.add(r.hint());
                continue;
            }
            theirGoods = theirGoods.add(r.amount());
            if (blank(r.no())) {
                TheirDoc d = new TheirDoc(null);
                d.add(r, ourOrderNos);
                theirs.add(d);
            } else {
                String key = norm(r.no());
                if (!ourDocNos.contains(key) && ourOrderNos.contains(key)) {
                    key = key + "@" + r.date();
                }
                byNo.computeIfAbsent(key, k -> {
                    TheirDoc d = new TheirDoc(r.no());
                    theirs.add(d);
                    return d;
                }).add(r, ourOrderNos);
            }
        }

        Map<TheirDoc, OurDoc> hit = new LinkedHashMap<>();
        // 精确匹配先扫完整张表，不能让先出现的采购单弱匹配抢占它。
        // 同日的候选和对方单据也用稳定字段排序，输入行序只影响展示序号。
        theirs.sort(Comparator.comparing((TheirDoc t) -> norm(t.no))
                .thenComparing(t -> t.date, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(t -> norm(t.orderNo)).thenComparing(t -> t.amount)
                .thenComparing(t -> t.qty, Comparator.nullsLast(Comparator.naturalOrder())));
        ours.sort(Comparator.comparing((OurDoc o) -> norm(o.no)).thenComparing(o -> o.type).thenComparingLong(o -> o.sourceId));
        for (TheirDoc t : theirs) {
            OurDoc o = nearest(t, ours.stream().filter(c -> !c.used && !norm(t.no).isEmpty()
                    && (norm(t.no).equals(norm(c.no)) || norm(t.no).equals(norm(c.deliveryNo)))).toList());
            if (o != null) {
                o.used = true;
                hit.put(t, o);
            }
        }
        List<BiPredicate<TheirDoc, OurDoc>> passes = List.of(
                (t, o) -> t.orderNos.contains(norm(o.orderNo)),
                (t, o) -> withinOrder(t, o) && days(t, o) <= DAY_WINDOW && sameQty(t, o),
                (t, o) -> withinOrder(t, o) && days(t, o) <= DAY_WINDOW && sameMoney(t, o));
        for (BiPredicate<TheirDoc, OurDoc> pass : passes) matchMutual(theirs, ours, hit, pass);

        Map<TheirDoc, List<String>> theirHints = new LinkedHashMap<>();
        Map<OurDoc, List<String>> ourHints = new LinkedHashMap<>();
        for (TheirDoc t : theirs) {
            if (hit.containsKey(t)) continue;
            for (int step = 0; step < passes.size(); step++) {
                BiPredicate<TheirDoc, OurDoc> pass = passes.get(step);
                List<OurDoc> candidates = best(ours.stream().filter(o -> !o.used && pass.test(t, o)).toList(), o -> rank(t, o));
                if (candidates.isEmpty()) continue;
                if (candidates.size() > 1 && !equivalentOurs(candidates)) {
                    String names = String.join("、", candidates.stream().map(StatementComparer::docNo).toList());
                    String order = blank(t.orderNo) ? t.no : t.orderNo;
                    String scope = switch (step) {
                        case 0 -> "采购单 / 生产单 " + order + " 下有 " + candidates.size() + " 张一样对得上";
                        case 1 -> "日期前后 3 天内有 " + candidates.size() + " 张数量一样的";
                        default -> "日期前后 3 天内有 " + candidates.size() + " 张金额一样的";
                    };
                    String hint = scope + "（" + names + "），没自动配，请核对";
                    theirHints.computeIfAbsent(t, k -> new ArrayList<>()).add(hint);
                    for (OurDoc o : candidates) ourHints.computeIfAbsent(o, k -> new ArrayList<>()).add(hint);
                } else {
                    OurDoc o = candidates.getFirst();
                    List<TheirDoc> reverse = best(theirs.stream().filter(c -> !hit.containsKey(c) && pass.test(c, o)).toList(), c -> rank(c, o));
                    String hint = reverse.size() > 1
                            ? "对方有 " + reverse.size() + " 处同样对得上我方 " + docNo(o) + "，没自动配，请核对"
                            : "我方 " + docNo(o) + " 还与其他对方记录对得上，没自动配，请核对";
                    theirHints.computeIfAbsent(t, k -> new ArrayList<>()).add(hint);
                    for (TheirDoc c : reverse) theirHints.computeIfAbsent(c, k -> new ArrayList<>()).add(hint);
                    ourHints.computeIfAbsent(o, k -> new ArrayList<>()).add(hint);
                }
                break;
            }
        }

        List<Row> rows = new ArrayList<>();
        BigDecimal netted = BigDecimal.ZERO;
        for (TheirDoc t : theirs) {
            OurDoc o = hit.get(t);
            if (o == null) {
                rows.add(new Row(null, Outcome.THEIRS_ONLY, t.view(), null, null, t.amount, null, hints(t.hints, theirHints.getOrDefault(t, List.of()))));
                continue;
            }
            // 回货有次品：对方写的是扣了次品的金额，就按扣了的比，这部分扣款不再进扣款合计
            BigDecimal ourAmount = o.amount;
            if (o.deduct.signum() != 0 && !sameAmount(t.amount, o.amount) && sameAmount(t.amount, o.net())) {
                ourAmount = o.net();
                netted = netted.add(o.deduct);
            }
            BigDecimal diffQty = t.qty != null && o.qty != null ? t.qty.subtract(o.qty) : null;
            BigDecimal diffAmount = t.amount.subtract(ourAmount);
            boolean same = (diffQty == null || diffQty.abs().compareTo(QTY_TOLERANCE) < 0) && diffAmount.abs().compareTo(AMOUNT_TOLERANCE) <= 0;
            rows.add(new Row(null, same ? Outcome.MATCH : Outcome.DIFF, t.view(), ours(o, ourAmount), diffQty, diffAmount, null, hints(t.hints, List.of())));
        }
        for (OurDoc o : ours) {
            if (!o.used) {
                rows.add(new Row(null, Outcome.OURS_ONLY, null, ours(o, o.amount), null, o.amount.negate(), null, hints(ourHints.getOrDefault(o, List.of()), List.of())));
            }
        }
        rows.sort(Comparator.comparing(StatementComparer::dateOf, Comparator.nullsLast(Comparator.naturalOrder())));

        // 扣款合计：我方 = 扣款登记 + 回货次品（对方按扣了次品写的那几张不算）
        BigDecimal receiptDeduct = ours.stream().map(o -> o.deduct).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal ourDeductTotal = ourDeduct.add(receiptDeduct).subtract(netted);
        if (ourDeductTotal.signum() != 0 || theirDeduct.signum() != 0) {
            BigDecimal diff = theirDeduct.subtract(ourDeductTotal);
            Outcome outcome = diff.abs().compareTo(AMOUNT_TOLERANCE) <= 0 ? Outcome.MATCH
                    : theirDeduct.signum() == 0 ? Outcome.OURS_ONLY : ourDeductTotal.signum() == 0 ? Outcome.THEIRS_ONLY : Outcome.DIFF;
            Their their = theirDeduct.signum() == 0 ? null : new Their(deductRows.stream().sorted().toList(), null, null, "扣款合计", null, theirDeduct, true);
            Ours our = ourDeductTotal.signum() == 0 ? null
                    : new Ours(StatementSourceType.DEDUCTION, null, null, null, null, "扣款合计（扣款登记、回货次品）", null, ourDeductTotal);
            // 扣款少扣了，对方的应付就多：金额差按"对方应付 − 我方应付"的方向记
            rows.add(new Row(null, outcome, their, our, null, ourDeductTotal.subtract(theirDeduct), null, hints(deductHints, List.of())));
        }

        List<Row> keyed = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            keyed.add(new Row(String.valueOf(i + 1), r.outcome(), r.their(), r.ours(), r.diffQty(), r.diffAmount(), null, r.hint()));
        }
        return new Compared(keyed, theirGoods, theirDeduct, theirRows.size());
    }

    /**
     * 每轮接受双向唯一最优；同时应用后重算剩余候选。
     * 数量、日期、金额（含次品净额）完全一样的候选按稳定顺序配第一张，
     * 只有配谁会影响比对差异的平分才保留为歧义。
     */
    private static void matchMutual(List<TheirDoc> theirs, List<OurDoc> ours, Map<TheirDoc, OurDoc> hit,
                                    BiPredicate<TheirDoc, OurDoc> pass) {
        while (true) {
            Map<TheirDoc, OurDoc> next = new LinkedHashMap<>();
            for (TheirDoc t : theirs) {
                if (hit.containsKey(t)) continue;
                List<OurDoc> preferred = best(ours.stream().filter(o -> !o.used && pass.test(t, o)).toList(), o -> rank(t, o));
                if (preferred.isEmpty() || (preferred.size() > 1 && !equivalentOurs(preferred))) continue;
                OurDoc o = preferred.getFirst();
                List<TheirDoc> reverse = best(theirs.stream().filter(c -> !hit.containsKey(c) && pass.test(c, o)).toList(), c -> rank(c, o));
                if (!reverse.isEmpty() && (reverse.size() == 1 || equivalentTheirs(reverse)) && reverse.getFirst() == t) next.put(t, o);
            }
            if (next.isEmpty()) return;
            next.forEach((t, o) -> { hit.put(t, o); o.used = true; });
        }
    }

    private static String docNo(OurDoc o) {
        return blank(o.no) ? String.valueOf(o.sourceId) : o.no;
    }

    private static boolean equivalentOurs(List<OurDoc> candidates) {
        OurDoc first = candidates.getFirst();
        return candidates.stream().allMatch(o -> Objects.equals(first.date, o.date)
                && equalNumber(first.qty, o.qty) && equalNumber(first.amount, o.amount) && equalNumber(first.net(), o.net()));
    }

    private static boolean equivalentTheirs(List<TheirDoc> candidates) {
        TheirDoc first = candidates.getFirst();
        return candidates.stream().allMatch(t -> Objects.equals(first.date, t.date)
                && equalNumber(first.qty, t.qty) && equalNumber(first.amount, t.amount));
    }

    private static boolean equalNumber(BigDecimal a, BigDecimal b) {
        return a == null || b == null ? a == b : a.compareTo(b) == 0;
    }

    private record Rank(int qty, long days, int amount) implements Comparable<Rank> {
        @Override public int compareTo(Rank other) {
            int c = Integer.compare(qty, other.qty);
            if (c == 0) c = Long.compare(days, other.days);
            return c == 0 ? Integer.compare(amount, other.amount) : c;
        }
    }

    private static Rank rank(TheirDoc t, OurDoc o) {
        return new Rank(sameQty(t, o) ? 0 : 1, days(t, o), sameMoney(t, o) ? 0 : 1);
    }

    private static <T> List<T> best(List<T> candidates, Function<T, Rank> rank) {
        Rank min = candidates.stream().map(rank).min(Comparator.naturalOrder()).orElse(null);
        return candidates.stream().filter(c -> rank.apply(c).equals(min)).toList();
    }

    private static boolean sameQty(TheirDoc t, OurDoc o) {
        return t.qty != null && o.qty != null && t.qty.subtract(o.qty).abs().compareTo(QTY_TOLERANCE) < 0;
    }

    /** 对方明确写了我方已有的采购 / 生产单时，后续弱匹配也不能跨单。正反候选和提示共用此约束。 */
    private static boolean withinOrder(TheirDoc t, OurDoc o) {
        return t.orderNos.isEmpty() || t.orderNos.contains(norm(o.orderNo));
    }

    private static boolean sameMoney(TheirDoc t, OurDoc o) {
        return sameAmount(t.amount, o.amount) || sameAmount(t.amount, o.net());
    }

    private static long days(TheirDoc t, OurDoc o) {
        return t.date == null || o.date == null ? Long.MAX_VALUE : Math.abs(ChronoUnit.DAYS.between(t.date, o.date));
    }

    private static String hints(List<String> inferred, List<String> ambiguous) {
        List<String> parts = new ArrayList<>(inferred.stream().distinct().sorted().limit(3).toList());
        parts.addAll(ambiguous.stream().distinct().sorted().limit(3).toList());
        return parts.isEmpty() ? null : String.join("；", parts);
    }

    private static OurDoc nearest(TheirDoc t, List<OurDoc> candidates) {
        if (candidates.isEmpty()) {
            return null;
        }
        if (t.date == null) {
            return candidates.getFirst();
        }
        return candidates.stream().min(Comparator.comparingLong(o -> o.date == null ? Long.MAX_VALUE
                : Math.abs(ChronoUnit.DAYS.between(t.date, o.date)))).orElseThrow();
    }

    private static Ours ours(OurDoc o, BigDecimal amount) {
        return new Ours(o.type, o.sourceId, o.no, o.deliveryNo, o.date, o.description(), o.qty, amount);
    }

    private static LocalDate dateOf(Row r) {
        if (r.their() != null && r.their().date() != null) {
            return r.their().date();
        }
        return r.ours() == null ? null : r.ours().date();
    }

    private static boolean sameAmount(BigDecimal a, BigDecimal b) {
        return a.subtract(b).abs().compareTo(AMOUNT_TOLERANCE) <= 0;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /** 单号比较：去空白、横杠，大写 */
    static String norm(String s) {
        return s == null ? "" : s.replaceAll("[\\s\\-_/]", "").toUpperCase(Locale.ROOT);
    }
}
