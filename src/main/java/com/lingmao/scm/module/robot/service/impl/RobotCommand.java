package com.lingmao.scm.module.robot.service.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 私聊里发来的一句话是什么命令（RFC 035 §3.3）。只认整句：「审核过的采购单有哪些」这种不算命令，交给助手。
 * 全角数字、空格、标点先换成半角；数字之间空格、逗号、顿号、"和"都行，「1-3」是 1 到 3。
 *
 * @param kind    命令
 * @param numbers 通过、驳回的编号（从 1 起）
 * @param text    绑定的数字、驳回的原因、问的话
 */
record RobotCommand(Kind kind, List<Integer> numbers, String text) {

    enum Kind { HELP, PENDING, APPROVE, APPROVE_ALL, REJECT, BIND, UNBIND, NEW_CHAT, ASK }

    /** 一次最多通过几张（列表最多 20 张） */
    static final int MAX_NUMBER = 99;

    private static final Pattern BIND = Pattern.compile("^(?:绑定\\s*)?(\\d{6})$");
    private static final Pattern HELP = Pattern.compile("^(?:帮助|help|\\?|怎么用|命令|菜单)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PENDING = Pattern.compile("^(?:待审|待审核|待我审|待我审核|审核|审批|待审批|待办)$");
    private static final Pattern APPROVE_ALL = Pattern.compile("^(?:全部|全都|都|全)(?:通过|同意|审过|批准)$");
    private static final String NUMS = "(\\d+(?:\\s*[-~到至]\\s*\\d+)?(?:\\s*[,、和\\s]\\s*\\d+(?:\\s*[-~到至]\\s*\\d+)?)*)";
    private static final Pattern APPROVE = Pattern.compile("^(?:通过|同意|过|批准|审过)\\s*" + NUMS + "?$");
    private static final Pattern APPROVE_AFTER = Pattern.compile("^" + NUMS + "\\s*(?:通过|同意|批准)$");
    private static final Pattern REJECT = Pattern.compile("^(?:驳回|退回|不通过|拒绝)\\s*(\\d+)\\s*[,:、\\s]*(.*)$", Pattern.DOTALL);
    private static final Pattern REJECT_BARE = Pattern.compile("^(?:驳回|退回|不通过|拒绝)$");
    private static final Pattern UNBIND = Pattern.compile("^(?:解绑|解除绑定|取消绑定)$");
    private static final Pattern NEW_CHAT = Pattern.compile("^(?:新对话|新话题|重新开始|换个话题)$");
    private static final Pattern RANGE = Pattern.compile("(\\d+)\\s*[-~到至]\\s*(\\d+)|(\\d+)");

    static RobotCommand parse(String raw) {
        String text = normalize(raw);
        String bare = text.replaceAll("[。.!！~～]+$", "").strip();
        Matcher m;
        if ((m = BIND.matcher(bare)).matches()) {
            return new RobotCommand(Kind.BIND, List.of(), m.group(1));
        }
        if (HELP.matcher(bare).matches()) {
            return of(Kind.HELP);
        }
        if (PENDING.matcher(bare).matches()) {
            return of(Kind.PENDING);
        }
        if (APPROVE_ALL.matcher(bare).matches()) {
            return of(Kind.APPROVE_ALL);
        }
        if ((m = APPROVE.matcher(bare)).matches() || (m = APPROVE_AFTER.matcher(bare)).matches()) {
            return new RobotCommand(Kind.APPROVE, numbers(m.group(1)), null);
        }
        if ((m = REJECT.matcher(text)).matches()) {
            return new RobotCommand(Kind.REJECT, numbers(m.group(1)), m.group(2).strip());
        }
        if (REJECT_BARE.matcher(bare).matches()) {
            return new RobotCommand(Kind.REJECT, List.of(), "");
        }
        if (UNBIND.matcher(bare).matches()) {
            return of(Kind.UNBIND);
        }
        if (NEW_CHAT.matcher(bare).matches()) {
            return of(Kind.NEW_CHAT);
        }
        return new RobotCommand(Kind.ASK, List.of(), text);
    }

    private static RobotCommand of(Kind kind) {
        return new RobotCommand(kind, List.of(), null);
    }

    /**
     * 「1 3」「1,3」「1-3」→ [1, 3] / [1, 2, 3]；去重、按出现的顺序。单个的编号原样留着（0、100 也留，由调用方说"清单里没有"），
     * 范围只展开到 MAX_NUMBER
     */
    private static List<Integer> numbers(String s) {
        List<Integer> out = new ArrayList<>();
        if (s == null) {
            return out;
        }
        Matcher m = RANGE.matcher(s);
        while (m.find()) {
            int from;
            int to;
            if (m.group(3) != null) {
                int n = toInt(m.group(3));
                if (!out.contains(n)) {
                    out.add(n);
                }
                continue;
            } else {
                from = toInt(m.group(1));
                to = toInt(m.group(2));
            }
            for (int i = Math.min(from, to); i <= Math.max(from, to) && i <= MAX_NUMBER; i++) {
                if (i >= 1 && !out.contains(i)) {
                    out.add(i);
                }
            }
        }
        return out;
    }

    private static int toInt(String digits) {
        return digits.length() > 6 ? 999_999 : Integer.parseInt(digits);
    }

    /** 全角数字、字母、空格、标点换成半角；去掉开头的 @机器人 */
    static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(raw.length());
        for (char c : raw.toCharArray()) {
            if (c == '　') {
                b.append(' ');
            } else if (c >= '！' && c <= '～') {
                b.append((char) (c - 0xFEE0));
            } else if (c == '，') {
                b.append(',');
            } else if (c == '：') {
                b.append(':');
            } else {
                b.append(c);
            }
        }
        return b.toString().replaceAll("^@\\S+\\s+", "").strip();
    }
}
