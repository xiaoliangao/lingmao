package com.lingmao.scm.module.contract.service.impl;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** 人民币金额大写：12345.6 → 壹万贰仟叁佰肆拾伍元陆角整；负数前面加"负" */
final class RmbUpper {

    private static final String DIGITS = "零壹贰叁肆伍陆柒捌玖";
    private static final String[] UNITS = {"", "拾", "佰", "仟"};
    private static final String[] SECTIONS = {"", "万", "亿", "万亿"};

    private RmbUpper() {
    }

    static String of(BigDecimal amount) {
        if (amount == null) {
            return "";
        }
        BigDecimal v = amount.setScale(2, RoundingMode.HALF_UP);
        String sign = v.signum() < 0 ? "负" : "";
        v = v.abs();
        long yuan = v.longValue();
        int cents = v.subtract(BigDecimal.valueOf(yuan)).movePointRight(2).intValue();
        int jiao = cents / 10;
        int fen = cents % 10;
        if (yuan == 0 && cents == 0) {
            return "零元整";
        }
        StringBuilder sb = new StringBuilder(sign);
        if (yuan > 0) {
            sb.append(integer(yuan)).append('元');
        }
        if (jiao == 0 && fen == 0) {
            return sb.append('整').toString();
        }
        if (jiao > 0) {
            sb.append(DIGITS.charAt(jiao)).append('角');
        } else if (yuan > 0) {
            sb.append('零');
        }
        if (fen > 0) {
            sb.append(DIGITS.charAt(fen)).append('分');
        } else {
            sb.append('整');
        }
        return sb.toString();
    }

    /** 整数部分：每 4 位一节，从高到低；中间隔了零（整节是零，或这一节不满千）读一个"零" */
    private static String integer(long n) {
        java.util.List<Integer> parts = new java.util.ArrayList<>();
        while (n > 0) {
            parts.add((int) (n % 10000));
            n /= 10000;
        }
        StringBuilder sb = new StringBuilder();
        boolean gap = false;
        for (int i = parts.size() - 1; i >= 0; i--) {
            int p = parts.get(i);
            if (p == 0) {
                gap = sb.length() > 0;
                continue;
            }
            if (sb.length() > 0 && (gap || p < 1000)) {
                sb.append('零');
            }
            sb.append(section(p)).append(SECTIONS[i]);
            gap = false;
        }
        return sb.toString();
    }

    private static String section(int part) {
        StringBuilder sb = new StringBuilder();
        boolean zero = false;
        for (int i = 3; i >= 0; i--) {
            int d = part / (int) Math.pow(10, i) % 10;
            if (d == 0) {
                zero = sb.length() > 0;
            } else {
                if (zero) {
                    sb.append('零');
                    zero = false;
                }
                sb.append(DIGITS.charAt(d)).append(UNITS[i]);
            }
        }
        return sb.toString();
    }
}
