package com.lingmao.scm.module.robot.service.impl;

import com.lingmao.scm.module.robot.dto.PendingDoc;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 每个人在钉钉里的上下文（RFC 035 §3.3、§3.4），放在内存里：重启了就没了，回「待审」重新列、问数开新对话，不碍事。
 * 按系统账号记（换绑钉钉号也跟着人走）
 */
@Component
class RobotSessions {

    /** 「待审」列出来的清单多久内能用编号审 */
    static final Duration PENDING_TTL = Duration.ofHours(2);
    /** 多久没问就开新对话 */
    static final Duration CHAT_TTL = Duration.ofMinutes(30);

    private record Pending(List<PendingDoc> docs, Instant at, Set<String> done) {
    }

    private record Chat(String conversationId, Instant at) {
    }

    private final Clock clock;
    private final Map<Long, Pending> pending = new ConcurrentHashMap<>();
    private final Map<Long, Chat> chats = new ConcurrentHashMap<>();
    private final Map<Long, ReentrantLock> locks = new ConcurrentHashMap<>();

    RobotSessions(Clock clock) {
        this.clock = clock;
    }

    /** 上一次列出来的清单；没有、过期了是 null */
    List<PendingDoc> pending(long userId) {
        Pending p = pending.get(userId);
        if (p == null || p.at().plus(PENDING_TTL).isBefore(clock.instant())) {
            return null;
        }
        return p.docs();
    }

    void savePending(long userId, List<PendingDoc> docs) {
        pending.put(userId, new Pending(List.copyOf(docs), clock.instant(), ConcurrentHashMap.newKeySet()));
    }

    void clearPending(long userId) {
        pending.remove(userId);
    }

    /** 清单里这一张在钉钉里审过、驳回过了（再「全部通过」时跳过） */
    void markDone(long userId, PendingDoc doc) {
        Pending p = pending.get(userId);
        if (p != null) {
            p.done().add(key(doc));
        }
    }

    boolean isDone(long userId, PendingDoc doc) {
        Pending p = pending.get(userId);
        return p != null && p.done().contains(key(doc));
    }

    private static String key(PendingDoc doc) {
        return doc.type() + ":" + doc.id();
    }

    /** 接着问的对话；没有、太久没问了是 null */
    String conversation(long userId) {
        Chat c = chats.get(userId);
        if (c == null || c.at().plus(CHAT_TTL).isBefore(clock.instant())) {
            return null;
        }
        return c.conversationId();
    }

    void saveConversation(long userId, String conversationId) {
        if (conversationId != null) {
            chats.put(userId, new Chat(conversationId, clock.instant()));
        }
    }

    void resetConversation(long userId) {
        chats.remove(userId);
    }

    /** 同一个人的审单命令排队做（两条「通过」同时到，不会各审一遍） */
    ReentrantLock lock(long userId) {
        return locks.computeIfAbsent(userId, k -> new ReentrantLock());
    }
}
