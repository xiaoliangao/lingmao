package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkClient.Member;
import com.lingmao.scm.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 本人确认绑定钉钉（RFC 035 §3.2）：系统里给 6 位数字（10 分钟、每人一个），钉钉里发给机器人，
 * 发消息的钉钉号（钉钉服务器推来的 senderStaffId）就记到这个账号上，dingtalk_bind = CONFIRMED。机器人问数、审单只认这种。
 * 一个钉钉号只能确认给一个账号（V81 部分唯一索引）：已经确认给别的（还能用的）账号的不让绑，要换先在钉钉里回「解绑」；
 * 别的账号按名字、手动对上了这个钉钉号的清掉（对错了人），确认过、但账号已经停用的也清掉
 */
@Component
@RequiredArgsConstructor
class DingTalkSelfBind {

    static final Duration TTL = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final Clock clock;

    /** 确认的结果：绑到哪个账号（名字） */
    record Confirmed(long userId, String nickname) {
    }

    /** 我的绑定：dingtalk_bind、dingtalk_name；账号不在了是 null */
    String[] mine(long userId) {
        List<String[]> rows = jdbc.query("SELECT dingtalk_bind, dingtalk_name FROM sys_user WHERE id = ? AND deleted = false",
                (rs, n) -> new String[]{rs.getString(1), rs.getString(2)}, userId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** 换一个数字：旧的、过期的一起删 */
    @Transactional
    String issue(long userId) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update("DELETE FROM sys_dingtalk_bind_code WHERE user_id = ? OR expires_at < ?", userId, now);
        for (int i = 0; i < 8; i++) {
            String code = String.format("%06d", RANDOM.nextInt(1_000_000));
            int inserted = jdbc.update("""
                    INSERT INTO sys_dingtalk_bind_code (user_id, code, expires_at) VALUES (?, ?, ?)
                    ON CONFLICT (code) DO NOTHING
                    """, userId, code, now.plus(TTL));
            if (inserted == 1) {
                return code;
            }
        }
        throw new IllegalStateException("连着 8 次撞上别人的数字");
    }

    /** 同一个钉钉号的本人确认和姓名匹配排队。等到锁后用下一条语句查最新绑定。 */
    private void lockStaff(String staffId) {
        jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(7601, hashtext(?))", Integer.class, staffId);
    }

    /** 只写仍在用、姓名没变、尚未绑定的账号。查通讯录在事务外。 */
    @Transactional
    boolean bindByName(long userId, String nickname, Member member) {
        lockStaff(member.userId());
        return jdbc.update("""
                UPDATE sys_user SET dingtalk_user_id = ?, dingtalk_name = ?, dingtalk_bind = 'NAME'
                WHERE id = ? AND nickname = ? AND dingtalk_user_id IS NULL AND dingtalk_bind IS NULL
                  AND NOT EXISTS (SELECT 1 FROM sys_user WHERE dingtalk_user_id = ? AND dingtalk_bind = 'CONFIRMED' AND deleted = false)
                  AND\s""" + DingTalkRecipients.REACHABLE, member.userId(), member.name(), userId, nickname, member.userId()) == 1;
    }

    /** 钉钉里发来数字：对上了记成本人确认；对不上抛 BizException（原因给发消息的人看） */
    @Transactional
    Confirmed confirm(String staffId, String nick, String code) {
        List<Long> owners = jdbc.queryForList("SELECT user_id FROM sys_dingtalk_bind_code WHERE code = ? AND expires_at > ? FOR UPDATE",
                Long.class, code, OffsetDateTime.now(clock));
        if (owners.isEmpty()) {
            throw new BizException("这个数字不对或者过期了：在系统里点左下角自己的名字 › 绑定钉钉，看新的数字");
        }
        long userId = owners.getFirst();
        jdbc.update("DELETE FROM sys_dingtalk_bind_code WHERE user_id = ?", userId);
        List<String> names = jdbc.queryForList("SELECT nickname FROM sys_user WHERE id = ? AND " + DingTalkRecipients.REACHABLE,
                String.class, userId);
        if (names.isEmpty()) {
            throw new BizException("这个系统账号已停用，或者是工厂账号，不能绑钉钉");
        }
        lockStaff(staffId);
        List<String> holders = jdbc.queryForList("""
                SELECT nickname FROM sys_user WHERE dingtalk_user_id = ? AND dingtalk_bind = 'CONFIRMED' AND id <> ? AND\s"""
                + DingTalkRecipients.REACHABLE, String.class, staffId, userId);
        if (!holders.isEmpty()) {
            // 抛出去整个事务回滚，数字还在：解绑以后再发一次同一个数字就行
            throw new BizException("这个钉钉已经绑了系统账号「" + holders.getFirst() + "」。要换账号，先回「解绑」，再发一次这个数字");
        }
        // 别的账号上的这个钉钉号都清掉：按名字、手动对上的是对错了人；确认过的只剩停用、删掉的账号
        jdbc.update("""
                UPDATE sys_user SET dingtalk_user_id = NULL, dingtalk_name = NULL, dingtalk_bind = NULL
                WHERE dingtalk_user_id = ? AND id <> ?
                """, staffId, userId);
        jdbc.update("UPDATE sys_user SET dingtalk_user_id = ?, dingtalk_name = ?, dingtalk_bind = 'CONFIRMED' WHERE id = ?",
                staffId, nick == null || nick.isBlank() ? null : nick.strip(), userId);
        return new Confirmed(userId, names.getFirst());
    }

    /** 本人确认绑到这个钉钉号、现在还能用的账号；没有是 null */
    Long confirmedUser(String staffId) {
        List<Long> ids = jdbc.queryForList("SELECT id FROM sys_user WHERE dingtalk_user_id = ? AND dingtalk_bind = 'CONFIRMED' AND "
                + DingTalkRecipients.REACHABLE, Long.class, staffId);
        return ids.isEmpty() ? null : ids.getFirst();
    }

    /** 解开一个账号的对应（不管是怎么对上的），连同没用的数字 */
    @Transactional
    void unbindUser(long userId) {
        jdbc.update("UPDATE sys_user SET dingtalk_user_id = NULL, dingtalk_name = NULL, dingtalk_bind = NULL WHERE id = ?", userId);
        jdbc.update("DELETE FROM sys_dingtalk_bind_code WHERE user_id = ?", userId);
    }

    /** 钉钉里回「解绑」：解开本人确认绑到这个钉钉号的账号，返回解开了几个 */
    int unbindStaff(String staffId) {
        return jdbc.update("""
                UPDATE sys_user SET dingtalk_user_id = NULL, dingtalk_name = NULL, dingtalk_bind = NULL
                WHERE dingtalk_user_id = ? AND dingtalk_bind = 'CONFIRMED'
                """, staffId);
    }

    long confirmedCount() {
        Long n = jdbc.queryForObject("SELECT count(*) FROM sys_user WHERE dingtalk_bind = 'CONFIRMED' AND " + DingTalkRecipients.REACHABLE,
                Long.class);
        return n == null ? 0 : n;
    }
}
