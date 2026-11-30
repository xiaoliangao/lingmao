package com.lingmao.scm.module.contract.service.impl;

import com.lingmao.scm.module.contract.dto.PlaceholderVO;
import com.lingmao.scm.module.contract.entity.ContractKind;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 模板里能写的占位符（PRD §6.11.1 那张表，一个不多一个不少；模板页照这里列）。
 * only = 只有这种合同能用；null = 两种都能用。numeric = 一格里只有它时填成数字
 */
final class ContractPlaceholders {

    static final String DETAIL = "明细";

    record Def(String name, String group, String note, ContractKind only, boolean numeric) {
    }

    private static final String CONTRACT = "合同";
    private static final String PARTY_A = "甲方（单据上的主体公司）";
    private static final String PARTY_B = "乙方（供应商档案）";
    private static final String DOC = "单据（两类都能用）";
    private static final String PO_ONLY = "只有采购合同能用";
    private static final String PRD_ONLY = "只有加工合同能用";
    private static final String TOTAL = "明细和金额";

    static final List<Def> ALL = List.of(
            new Def("合同编号", CONTRACT, "生成时自动编：HT + 日期 + 4 位", null, false),
            new Def("签订日期", CONTRACT, "默认生成当天", null, false),
            new Def("甲方", PARTY_A, "主体公司全称", null, false),
            new Def("甲方信用代码", PARTY_A, "", null, false),
            new Def("甲方地址", PARTY_A, "", null, false),
            new Def("甲方电话", PARTY_A, "", null, false),
            new Def("甲方经办人", PARTY_A, "采购单取采购员，生产单取跟单员", null, false),
            new Def("乙方", PARTY_B, "供应商全称", null, false),
            new Def("乙方信用代码", PARTY_B, "", null, false),
            new Def("乙方地址", PARTY_B, "", null, false),
            new Def("乙方联系人", PARTY_B, "", null, false),
            new Def("乙方电话", PARTY_B, "", null, false),
            new Def("乙方开户行", PARTY_B, "", null, false),
            new Def("乙方账号", PARTY_B, "", null, false),
            new Def("单号", DOC, "采购单号或生产单号", null, false),
            new Def("下单日期", DOC, "", null, false),
            new Def("交货日期", DOC, "", null, false),
            new Def("结算方式", DOC, "月结、现结、货到付款……；单据上没填取供应商的", null, false),
            new Def("账期", DOC, "供应商账期，如「30 天」", null, false),
            new Def("税率", DOC, "如「13%」；单据上没填取供应商的", null, false),
            new Def("发票类型", DOC, "供应商的", null, false),
            new Def("备注", DOC, "单据备注", null, false),
            new Def("含税", PO_ONLY, "含税 / 不含税", ContractKind.PURCHASE, false),
            new Def("交货地点", PO_ONLY, "收货仓库和地址", ContractKind.PURCHASE, false),
            new Def("款号", PRD_ONLY, "", ContractKind.PRODUCTION, false),
            new Def("款式名称", PRD_ONLY, "", ContractKind.PRODUCTION, false),
            new Def("加工方式", PRD_ONLY, "", ContractKind.PRODUCTION, false),
            new Def("加工单价", PRD_ONLY, "元 / 件；成品采购单是成品单价（含料）", ContractKind.PRODUCTION, true),
            new Def("条款", PRD_ONLY, "生产单上写的条款", ContractKind.PRODUCTION, false),
            new Def(DETAIL, TOTAL, "单独占一格，写在明细表左上角；生成时往右往下展开成表（表头、每行、合计），下面的内容往下挪。"
                    + "采购合同每行一个物料，加工合同是颜色 × 尺码", null, false),
            new Def("数量合计", TOTAL, "采购单按采购单位合计（如「1,200 米」），生产单是件数", null, false),
            new Def("金额", TOTAL, "数字，如 12,345.60", null, true),
            new Def("金额大写", TOTAL, "如「壹万贰仟叁佰肆拾伍元陆角整」", null, false));

    private ContractPlaceholders() {
    }

    /** 这种合同能用的占位符名 */
    static Set<String> namesFor(ContractKind kind) {
        Set<String> names = new LinkedHashSet<>();
        ALL.stream().filter(d -> d.only() == null || d.only() == kind).forEach(d -> names.add(d.name()));
        return names;
    }

    static boolean numeric(String name) {
        return ALL.stream().anyMatch(d -> d.numeric() && d.name().equals(name));
    }

    static List<PlaceholderVO> vos() {
        return ALL.stream().map(d -> new PlaceholderVO(d.name(), d.group(), d.note(), d.only())).toList();
    }
}
