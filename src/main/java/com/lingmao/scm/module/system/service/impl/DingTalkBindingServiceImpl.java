package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkClient;
import com.lingmao.scm.common.dingtalk.DingTalkClient.DingTalkException;
import com.lingmao.scm.common.dingtalk.DingTalkClient.Member;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.system.dto.DingTalkMemberVO;
import com.lingmao.scm.module.system.dto.DingTalkUserVO;
import com.lingmao.scm.module.system.dto.DingTalkUsersVO;
import com.lingmao.scm.module.system.service.DingTalkBindingService;
import com.lingmao.scm.module.system.service.impl.DingTalkRecipients.Match;
import com.lingmao.scm.module.system.service.impl.DingTalkRecipients.UserRow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class DingTalkBindingServiceImpl implements DingTalkBindingService {

    /** 列表里没对上的在前 */
    private static final List<String> ORDER = List.of("GONE", "MANY", "SAME_NAME", "NONE", "UNKNOWN", "READY", "BOUND");

    private final DingTalkClient client;
    private final DingTalkDirectory directory;
    private final DingTalkRecipients recipients;

    @Override
    public DingTalkUsersVO users() {
        return view(false, null);
    }

    @Override
    public DingTalkUsersVO matchByName() {
        requireConfigured();
        int bound;
        try {
            bound = recipients.matchAll(true);
        } catch (DingTalkException e) {
            throw new BizException(e.getMessage());
        }
        return view(false, bound);
    }

    @Override
    public List<DingTalkMemberVO> members() {
        List<Member> members = fetch(true);
        Map<String, List<String>> boundTo = recipients.reachableUsers().stream().filter(u -> u.dingUserId() != null)
                .collect(Collectors.groupingBy(UserRow::dingUserId, Collectors.mapping(UserRow::nickname, Collectors.toList())));
        return members.stream()
                .sorted(Comparator.comparing(Member::name))
                .map(m -> new DingTalkMemberVO(m.userId(), m.name(), m.depts(), boundTo.getOrDefault(m.userId(), List.of())))
                .toList();
    }

    @Override
    public void bind(long userId, String dingUserId) {
        UserRow u = recipients.reachableUsers().stream().filter(x -> x.id() == userId).findFirst()
                .orElseThrow(() -> new BizException(404, "没有这个账号，或者已停用、是工厂账号（工厂账号不推钉钉）"));
        Member m = DingTalkRecipients.byId(fetch(false)).get(dingUserId);
        if (m == null) {
            m = DingTalkRecipients.byId(fetch(true)).get(dingUserId);
        }
        if (m == null) {
            throw new BizException("钉钉的应用通讯录范围里没有这个人，刷新一下再选");
        }
        recipients.bind(u.id(), m, "MANUAL");
    }

    @Override
    public void unbind(long userId) {
        recipients.bind(userId, null, null);
    }

    @Override
    public void matchQuietly() {
        if (!client.configured()) {
            return;
        }
        try {
            int bound = recipients.matchAll(false);
            if (bound > 0) {
                log.info("dingtalk_matched_by_name count={}", bound);
            }
        } catch (RuntimeException e) {
            log.warn("dingtalk_match_failed {}", e.getMessage());
        }
    }

    private void requireConfigured() {
        if (!client.configured()) {
            throw new BizException("钉钉还没配置：在上面填钉钉应用的 Client ID、Client Secret");
        }
    }

    private List<Member> fetch(boolean fresh) {
        requireConfigured();
        try {
            return directory.members(fresh);
        } catch (DingTalkException e) {
            throw new BizException(e.getMessage());
        }
    }

    /** 每个账号的状态；通讯录取不到时没对上的算 UNKNOWN */
    private DingTalkUsersVO view(boolean fresh, Integer newlyBound) {
        List<Member> members = null;
        String error = null;
        if (!client.configured()) {
            error = "钉钉还没配置";
        } else {
            try {
                members = directory.members(fresh);
            } catch (DingTalkException e) {
                error = e.getMessage();
            }
        }
        List<UserRow> users = recipients.reachableUsers();
        Map<String, Long> counts = users.stream()
                .collect(Collectors.groupingBy(u -> DingTalkRecipients.norm(u.nickname()), Collectors.counting()));
        Map<String, Member> byId = members == null ? Map.of() : DingTalkRecipients.byId(members);
        List<DingTalkUserVO> rows = new ArrayList<>();
        for (UserRow u : users) {
            String state;
            int candidates = 0;
            if (u.dingUserId() != null) {
                state = members != null && !byId.containsKey(u.dingUserId()) ? "GONE" : "BOUND";
            } else if (members == null) {
                state = "UNKNOWN";
            } else {
                Match m = DingTalkRecipients.match(u.nickname(), members, counts.getOrDefault(DingTalkRecipients.norm(u.nickname()), 0L));
                state = m.state();
                candidates = m.candidates();
            }
            rows.add(new DingTalkUserVO(u.id(), u.username(), u.nickname(), u.dingUserId(), u.dingName(), u.bind(), state, candidates));
        }
        rows.sort(Comparator.comparingInt((DingTalkUserVO r) -> ORDER.indexOf(r.state())));
        return new DingTalkUsersVO(error, members == null ? null : members.size(), newlyBound, rows);
    }
}
