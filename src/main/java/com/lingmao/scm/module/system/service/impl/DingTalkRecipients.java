package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkClient.DingTalkException;
import com.lingmao.scm.common.dingtalk.DingTalkClient.Member;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 系统用户 → 钉钉 userid（RFC 022 §3.1，用户 11-30：不按手机号，按名字）：
 * 系统里的名字（nickname）和应用通讯录范围里某个人的钉钉名字一样，并且两边都只有一个叫这个名字的，就对上，记在
 * sys_user.dingtalk_user_id（dingtalk_bind = NAME）；以后一直用它，系统里改了名字也不重新对。
 * 对不上（钉钉里没有、钉钉里重名、系统里重名）的发不了，管理员在 管理后台 › 消息推送 手动选（MANUAL）。
 * 名字比较时去掉所有空白、不分大小写。停用、删了、工厂账号的不发
 */
@Component
@RequiredArgsConstructor
class DingTalkRecipients {

    /** 能收钉钉消息的账号 */
    static final String REACHABLE = "deleted = false AND status = 1 AND partner_id IS NULL";

    private final JdbcTemplate jdbc;
    private final DingTalkDirectory directory;

    /** 发不了的原因（给管理员看的一句话） */
    static final class NoRecipient extends RuntimeException {
        NoRecipient(String reason) {
            super(reason);
        }
    }

    record UserRow(long id, String username, String nickname, boolean reachable, String dingUserId, String dingName, String bind) {
    }

    /**
     * 按名字对一个人的结果：member 不是 null 就能对上；state 是 READY 能对上 / NONE 钉钉里没有 / MANY 钉钉里重名 /
     * SAME_NAME 系统里重名；candidates 是钉钉里同名的有几个
     */
    record Match(Member member, String state, int candidates, String reason) {
    }

    /** 钉钉 userid；发不了抛 NoRecipient，钉钉连不上抛 DingTalkException（errcode -1，发件箱重试） */
    String resolve(long userId) {
        List<UserRow> rows = jdbc.query("SELECT " + COLUMNS + " FROM sys_user WHERE id = ?", DingTalkRecipients::row, userId);
        if (rows.isEmpty() || !rows.getFirst().reachable()) {
            throw new NoRecipient("收件人已停用、删除，或是工厂账号（工厂账号不推钉钉）");
        }
        UserRow u = rows.getFirst();
        if (u.dingUserId() != null) {
            return u.dingUserId();
        }
        List<Member> members;
        try {
            members = directory.members(false);
        } catch (DingTalkException e) {
            if (e.errcode() == -1) {
                throw e;
            }
            throw new NoRecipient(u.nickname() + " 还没对应钉钉里的人，按名字找时钉钉报错：" + e.getMessage());
        }
        long sameName = reachableUsers().stream().filter(x -> norm(x.nickname()).equals(norm(u.nickname()))).count();
        Match m = match(u.nickname(), members, sameName);
        if (m.member() == null) {
            throw new NoRecipient(m.reason());
        }
        if (confirmedIds().contains(m.member().userId())) {
            throw new NoRecipient("钉钉里叫「" + u.nickname() + "」的人已经本人确认绑了别的账号：在 管理后台 › 消息推送 里手动选，或者让本人在系统里绑定钉钉");
        }
        bind(userId, m.member(), "NAME");
        return m.member().userId();
    }

    /** 还没对应的人一起按名字对一遍，返回新对上了几个；钉钉报错抛 DingTalkException */
    int matchAll(boolean fresh) {
        List<Member> members = directory.members(fresh);
        List<UserRow> users = reachableUsers();
        Map<String, Long> counts = users.stream().collect(Collectors.groupingBy(u -> norm(u.nickname()), Collectors.counting()));
        Set<String> confirmed = confirmedIds();
        int bound = 0;
        for (UserRow u : users) {
            if (u.dingUserId() != null) {
                continue;
            }
            Match m = match(u.nickname(), members, counts.getOrDefault(norm(u.nickname()), 0L));
            // 本人确认绑给了别的账号的钉钉号不再按名字给这个账号（RFC 035 §3.2）
            if (m.member() != null && !confirmed.contains(m.member().userId())) {
                bind(u.id(), m.member(), "NAME");
                bound++;
            }
        }
        return bound;
    }

    /** 本人确认绑定了的钉钉号（RFC 035）：按名字对时不再分给别的账号 */
    private Set<String> confirmedIds() {
        return new HashSet<>(jdbc.queryForList(
                "SELECT dingtalk_user_id FROM sys_user WHERE dingtalk_bind = 'CONFIRMED' AND deleted = false AND dingtalk_user_id IS NOT NULL",
                String.class));
    }

    /** 记下对应关系；member 是 null 是解除 */
    void bind(long userId, Member member, String how) {
        jdbc.update("UPDATE sys_user SET dingtalk_user_id = ?, dingtalk_name = ?, dingtalk_bind = ? WHERE id = ?",
                member == null ? null : member.userId(), member == null ? null : member.name(), member == null ? null : how, userId);
    }

    /** 能收钉钉消息的账号，按名字排 */
    List<UserRow> reachableUsers() {
        return jdbc.query("SELECT " + COLUMNS + " FROM sys_user WHERE " + REACHABLE + " ORDER BY nickname, id", DingTalkRecipients::row);
    }

    private static final String COLUMNS = "id, username, nickname, " + REACHABLE + " AS reachable, dingtalk_user_id, dingtalk_name, dingtalk_bind";

    private static UserRow row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new UserRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBoolean(4), rs.getString(5), rs.getString(6), rs.getString(7));
    }

    /** sameNameUsers：系统里（能收消息的账号）叫这个名字的有几个 */
    static Match match(String nickname, List<Member> members, long sameNameUsers) {
        String key = norm(nickname);
        List<Member> hits = key.isEmpty() ? List.of() : members.stream().filter(m -> norm(m.name()).equals(key)).toList();
        String where = "在 管理后台 › 消息推送 里手动选";
        if (hits.isEmpty()) {
            return new Match(null, "NONE", 0, "钉钉里（应用通讯录范围内）没有叫「" + nickname + "」的人：" + where + "，或者把系统里的名字改成和钉钉一样");
        }
        if (hits.size() > 1) {
            return new Match(null, "MANY", hits.size(), "钉钉里有 " + hits.size() + " 个叫「" + nickname + "」的人：" + where);
        }
        if (sameNameUsers > 1) {
            return new Match(null, "SAME_NAME", 1, "系统里有 " + sameNameUsers + " 个账号都叫「" + nickname + "」：" + where);
        }
        return new Match(hits.getFirst(), "READY", 1, null);
    }

    /** 去掉所有空白（含全角空格），不分大小写 */
    static String norm(String name) {
        return name == null ? "" : name.replaceAll("[\\s\\u3000]+", "").toLowerCase(Locale.ROOT);
    }

    /** userid → 人，手动选、看对应的人还在不在通讯录里用 */
    static Map<String, Member> byId(List<Member> members) {
        return members.stream().collect(Collectors.toMap(Member::userId, Function.identity(), (a, b) -> a));
    }
}
