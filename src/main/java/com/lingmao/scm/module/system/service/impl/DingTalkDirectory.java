package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkClient;
import com.lingmao.scm.common.dingtalk.DingTalkClient.Member;
import com.lingmao.scm.common.dingtalk.DingTalkSettingsSource;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 应用通讯录范围里的人（RFC 022 §3.1），按名字对应系统用户用：从钉钉拉一次缓存 10 分钟，换了 Client ID 重新拉。
 * 管理员点"按名字对一遍"、打开手动选人时要最新的（{@code fresh}）；发消息时对不上名字的人用缓存，
 * 一次推几十条不会把通讯录拉几十遍
 */
@Component
class DingTalkDirectory {

    static final Duration TTL = Duration.ofMinutes(10);

    private final DingTalkClient client;
    private final DingTalkSettingsSource settings;
    private final Clock clock;

    private record Snapshot(String owner, Instant at, List<Member> members) {
    }

    private volatile Snapshot cached;

    DingTalkDirectory(DingTalkClient client, DingTalkSettingsSource settings, Clock clock) {
        this.client = client;
        this.settings = settings;
        this.clock = clock;
    }

    /** 钉钉报错（没开权限、连不上）抛 DingTalkException */
    List<Member> members(boolean fresh) {
        String owner = String.valueOf(settings.current().clientId());
        Snapshot s = cached;
        Instant now = clock.instant();
        if (!fresh && s != null && s.owner().equals(owner) && now.isBefore(s.at().plus(TTL))) {
            return s.members();
        }
        List<Member> members = List.copyOf(client.members());
        cached = new Snapshot(owner, now, members);
        return members;
    }
}
