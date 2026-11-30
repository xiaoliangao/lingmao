package com.lingmao.scm.module.contract.service.impl;

import com.lingmao.scm.module.basic.entity.Company;
import com.lingmao.scm.module.basic.service.CompanyService;
import com.lingmao.scm.module.contract.entity.ContractFill;
import com.lingmao.scm.module.contract.entity.ContractSource;
import com.lingmao.scm.module.production.dto.ProductionDetailVO;
import com.lingmao.scm.module.production.dto.ProductionItemVO;
import com.lingmao.scm.module.production.service.ProductionOrderService;
import com.lingmao.scm.module.purchase.dto.PurchaseDetailVO;
import com.lingmao.scm.module.purchase.dto.PurchaseItemVO;
import com.lingmao.scm.module.purchase.service.PurchaseOrderService;
import com.lingmao.scm.module.supplier.dto.SupplierContractInfo;
import com.lingmao.scm.module.supplier.entity.SupplierStatus;
import com.lingmao.scm.module.supplier.service.SupplierService;
import com.lingmao.scm.module.system.service.DictDataService;
import com.lingmao.scm.security.FieldPermissions;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 从采购单、生产单和供应商档案取合同要的数（RFC 020 §3、§4）。
 * 单据走各自的 detail（数据范围、价格遮挡都在那里），所以调之前先要有价格权限（调用方查）
 */
@Component
@RequiredArgsConstructor
class ContractSources {

    /** 审核以后的状态（草稿、待审核、作废的不能出合同） */
    static final Set<String> APPROVED = Set.of("APPROVED", "RUNNING", "DONE", "CLOSED");

    private static final String MONEY = "#,##0.00";
    private static final String PRICE = "#,##0.00##";
    private static final String QTY = "#,##0.###";
    private static final String PCS = "#,##0";

    private final PurchaseOrderService purchaseOrderService;
    private final ProductionOrderService productionOrderService;
    private final SupplierService supplierService;
    private final CompanyService companyService;
    private final DictDataService dictDataService;

    /**
     * 一份还没存的合同：所有占位符的值（取不到的是空串）、明细表、金额，和不能生成的原因（还没查"已有有效合同"，那条调用方查）
     */
    record Draft(ContractSource source, long sourceId, String sourceNo, Long companyId, Long supplierId, String supplierName,
                 BigDecimal amount, Map<String, String> values, ContractFill.Table detail, List<String> problems) {
    }

    /** 能看这种合同的价格要的权限：采购合同看物料采购价，加工合同看加工价 */
    static String priceAuthority(ContractSource source) {
        return source == ContractSource.PURCHASE_ORDER ? FieldPermissions.COST : FieldPermissions.PRODUCTION;
    }

    /** 单据在不在我的数据范围里（不在 404） */
    void checkVisible(ContractSource source, long sourceId) {
        if (source == ContractSource.PURCHASE_ORDER) {
            purchaseOrderService.checkVisible(sourceId);
        } else {
            productionOrderService.checkVisible(sourceId);
        }
    }

    Draft draft(ContractSource source, long sourceId, String contractNo, LocalDate signDate) {
        return source == ContractSource.PURCHASE_ORDER
                ? purchase(purchaseOrderService.detail(sourceId), contractNo, signDate)
                : production(productionOrderService.detail(sourceId), contractNo, signDate);
    }

    private Draft purchase(PurchaseDetailVO d, String contractNo, LocalDate signDate) {
        SupplierContractInfo sup = supplierService.contractInfo(d.getSupplierId());
        Map<String, String> v = common(contractNo, signDate, d.getCompanyId(), d.getBuyerName(), sup);
        v.put("单号", d.getNo());
        v.put("下单日期", date(d.getOrderDate()));
        v.put("交货日期", date(d.getDeliveryDate()));
        v.put("结算方式", label("settle_method", first(d.getSettleMethod(), sup.ref().settleMethod())));
        v.put("税率", pct(d.getTaxPct() != null ? d.getTaxPct() : sup.ref().taxPct()));
        v.put("备注", nz(d.getRemark()));
        v.put("含税", d.isTaxIncluded() ? "含税" : "不含税");
        v.put("交货地点", Stream.of(d.getWarehouseName(), d.getWarehouseAddress()).filter(s -> s != null && !s.isBlank())
                .collect(Collectors.joining("，")));

        Map<String, String> units = dictDataService.labels("unit");
        List<List<String>> rows = new ArrayList<>();
        Map<String, BigDecimal> qtyByUnit = new LinkedHashMap<>();
        for (PurchaseItemVO it : d.getItems()) {
            String unit = units.getOrDefault(it.getPurchaseUnit(), nz(it.getPurchaseUnit()));
            rows.add(List.of(String.valueOf(it.getSeq()), nz(it.getMaterialCode()), nz(it.getMaterialName()), nz(it.getColorName()),
                    nz(it.getSpec()), unit, fmt(it.getQty(), QTY), fmt(it.getPrice(), PRICE), fmt(it.getAmount(), MONEY),
                    date(it.getDueDate() != null ? it.getDueDate() : d.getDeliveryDate())));
            qtyByUnit.merge(unit, it.getQty() == null ? BigDecimal.ZERO : it.getQty(), BigDecimal::add);
        }
        String qtyTotal = qtyByUnit.entrySet().stream().map(e -> fmt(e.getValue(), QTY) + " " + e.getKey()).collect(Collectors.joining("、"));
        List<String> headers = List.of("序号", "物料编码", "物料名称", "颜色", "规格", "单位", "数量", "单价", "金额", "交货日期");
        List<String> formats = Arrays.asList(null, null, null, null, null, null, QTY, PRICE, MONEY, null);
        List<String> total = new ArrayList<>(Collections.nCopies(headers.size(), ""));
        total.set(0, "合计");
        if (qtyByUnit.size() == 1) {
            total.set(6, fmt(qtyByUnit.values().iterator().next(), QTY));
        }
        total.set(8, fmt(d.getTotalAmount(), MONEY));
        v.put("数量合计", qtyTotal);
        amount(v, d.getTotalAmount());
        return new Draft(ContractSource.PURCHASE_ORDER, d.getId(), d.getNo(), d.getCompanyId(), d.getSupplierId(), sup.ref().name(),
                money(d.getTotalAmount()), v, new ContractFill.Table(headers, formats, rows, total),
                problems(d.getStatus(), sup));
    }

    private Draft production(ProductionDetailVO d, String contractNo, LocalDate signDate) {
        SupplierContractInfo sup = supplierService.contractInfo(d.getFactoryId());
        Map<String, String> v = common(contractNo, signDate, d.getCompanyId(), d.getMerchName(), sup);
        v.put("单号", d.getNo());
        v.put("下单日期", date(d.getOrderDate()));
        v.put("交货日期", date(d.getDueDate()));
        v.put("结算方式", label("settle_method", first(d.getSettleMethod(), sup.ref().settleMethod())));
        v.put("税率", pct(d.getTaxPct() != null ? d.getTaxPct() : sup.ref().taxPct()));
        v.put("备注", nz(d.getRemark()));
        v.put("款号", nz(d.getStyleCode()));
        v.put("款式名称", nz(d.getStyleName()));
        v.put("加工方式", label("process_mode", d.getProcessMode()));
        v.put("加工单价", fmt(d.getUnitPrice(), PRICE));
        v.put("条款", nz(d.getTerms()));

        // 颜色 × 尺码：颜色按明细里第一次出现的顺序，尺码按尺码组的顺序
        List<String> sizes = d.getSizes().isEmpty()
                ? d.getItems().stream().map(ProductionItemVO::getSizeCode).distinct().toList() : d.getSizes();
        Map<String, Map<String, Integer>> matrix = new LinkedHashMap<>();
        for (ProductionItemVO it : d.getItems()) {
            matrix.computeIfAbsent(nz(it.getColorName()), k -> new LinkedHashMap<>()).merge(it.getSizeCode(), it.getQty(), Integer::sum);
        }
        List<String> headers = new ArrayList<>();
        headers.add("颜色");
        headers.addAll(sizes);
        headers.add("合计");
        List<String> formats = new ArrayList<>();
        formats.add(null);
        sizes.forEach(s -> formats.add(PCS));
        formats.add(PCS);
        List<List<String>> rows = new ArrayList<>();
        int[] colTotals = new int[sizes.size()];
        int all = 0;
        for (Map.Entry<String, Map<String, Integer>> e : matrix.entrySet()) {
            List<String> row = new ArrayList<>();
            row.add(e.getKey());
            int sum = 0;
            for (int i = 0; i < sizes.size(); i++) {
                Integer q = e.getValue().get(sizes.get(i));
                row.add(q == null ? "" : fmt(BigDecimal.valueOf(q), PCS));
                if (q != null) {
                    sum += q;
                    colTotals[i] += q;
                }
            }
            row.add(fmt(BigDecimal.valueOf(sum), PCS));
            all += sum;
            rows.add(row);
        }
        List<String> total = new ArrayList<>();
        total.add("合计");
        for (int t : colTotals) {
            total.add(fmt(BigDecimal.valueOf(t), PCS));
        }
        total.add(fmt(BigDecimal.valueOf(all), PCS));
        v.put("数量合计", fmt(BigDecimal.valueOf(d.getTotalQty()), PCS) + " 件");
        amount(v, d.getTotalAmount());
        return new Draft(ContractSource.PRODUCTION_ORDER, d.getId(), d.getNo(), d.getCompanyId(), d.getFactoryId(), sup.ref().name(),
                money(d.getTotalAmount()), v, new ContractFill.Table(headers, formats, rows, total),
                problems(d.getStatus(), sup));
    }

    /** 两种合同都有的：合同、甲方、乙方、账期、发票类型 */
    private Map<String, String> common(String contractNo, LocalDate signDate, Long companyId, String handler, SupplierContractInfo sup) {
        Company c = companyService.getById(companyId);
        Map<String, String> v = new LinkedHashMap<>();
        v.put("合同编号", nz(contractNo));
        v.put("签订日期", date(signDate));
        v.put("甲方", nz(c.getName()));
        v.put("甲方信用代码", nz(c.getCreditCode()));
        v.put("甲方地址", nz(c.getAddress()));
        v.put("甲方电话", nz(c.getPhone()));
        v.put("甲方经办人", nz(handler));
        v.put("乙方", nz(sup.ref().name()));
        v.put("乙方信用代码", nz(sup.creditCode()));
        v.put("乙方地址", nz(sup.address()));
        v.put("乙方联系人", nz(sup.ref().contact()));
        v.put("乙方电话", nz(sup.ref().phone()));
        v.put("乙方开户行", nz(sup.bankName()));
        v.put("乙方账号", nz(sup.bankAccount()));
        v.put("账期", sup.ref().creditDays() == null ? "" : sup.ref().creditDays() + " 天");
        v.put("发票类型", label("invoice_type", sup.ref().invoiceType()));
        return v;
    }

    private static void amount(Map<String, String> v, BigDecimal amount) {
        v.put("金额", fmt(amount, MONEY));
        v.put("金额大写", amount == null ? "" : RmbUpper.of(amount));
    }

    /** PRD §6.11.2 不能出的情况（"已有有效合同"由调用方加） */
    private static List<String> problems(String docStatus, SupplierContractInfo sup) {
        List<String> out = new ArrayList<>();
        if (!APPROVED.contains(docStatus)) {
            out.add("单据还没审核，审核以后才能生成合同");
        }
        if (sup.ref().status() != SupplierStatus.ACTIVE) {
            out.add("供应商「" + sup.ref().name() + "」现在是「" + sup.ref().status().getLabel() + "」，合作中的才能出合同");
        }
        if (sup.creditCode() == null || sup.creditCode().isBlank()) {
            out.add("供应商「" + sup.ref().name() + "」没填统一社会信用代码，先到供应商资料里补上");
        }
        return out;
    }

    private String label(String dict, String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return dictDataService.labels(dict).getOrDefault(value, value);
    }

    private static String first(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String date(LocalDate d) {
        return d == null ? "" : d.toString();
    }

    private static String pct(BigDecimal p) {
        return p == null ? "" : p.stripTrailingZeros().toPlainString() + "%";
    }

    private static BigDecimal money(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP);
    }

    static String fmt(BigDecimal v, String pattern) {
        if (v == null) {
            return "";
        }
        DecimalFormat f = new DecimalFormat(pattern);
        f.setRoundingMode(RoundingMode.HALF_UP);
        return f.format(v);
    }
}
