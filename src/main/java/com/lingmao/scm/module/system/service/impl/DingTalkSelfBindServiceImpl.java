package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.system.dto.DingTalkBindCodeVO;
import com.lingmao.scm.module.system.dto.MyDingTalkVO;
import com.lingmao.scm.module.system.service.DingTalkRobotService;
import com.lingmao.scm.module.system.service.DingTalkSelfBindService;
import com.lingmao.scm.security.SharedRateLimiter;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;

@Service
@RequiredArgsConstructor
public class DingTalkSelfBindServiceImpl implements DingTalkSelfBindService {

    /** 同一个钉钉号 10 分钟最多试 5 次数字 */
    static final int TRIES = 5;
    static final Duration TRY_WINDOW = Duration.ofMinutes(10);

    private final DingTalkSelfBind store;
    private final DingTalkRobotService robot;
    private final SharedRateLimiter limiter;
    private final Clock clock;

    @Override
    public MyDingTalkVO mine(long userId) {
        String[] row = store.mine(userId);
        return new MyDingTalkVO(robot.enabled(), row == null ? null : row[0], row == null ? null : row[1]);
    }

    @Override
    public DingTalkBindCodeVO issueCode(long userId) {
        if (!robot.enabled()) {
            throw new BizException("管理员还没开钉钉机器人，现在绑不了");
        }
        String code = store.issue(userId);
        return new DingTalkBindCodeVO(code, OffsetDateTime.now(clock).plus(DingTalkSelfBind.TTL));
    }

    @Override
    public void unbind(long userId) {
        store.unbindUser(userId);
    }

    @Override
    public String confirm(String staffId, String nick, String code) {
        long wait = limiter.acquire("dingtalk-bind:" + staffId, TRIES, TRY_WINDOW);
        if (wait > 0) {
            throw new BizException("试太多次了，" + Math.max(1, (wait + 59) / 60) + " 分钟以后再发");
        }
        DingTalkSelfBind.Confirmed c;
        try {
            c = store.confirm(staffId, nick, code);
        } catch (DuplicateKeyException e) {
            // 同一个钉钉号同时发了两个账号的数字，另一个先绑上了（V81 部分唯一索引）
            throw new BizException("这个钉钉刚绑了别的账号。要换账号，先回「解绑」，再发一次这个数字");
        }
        return "绑好了：系统账号 **" + c.nickname() + "**。\n\n回「待审」看等你审的单，或者直接问我数据，比如「这周要交的订单」。";
    }

    @Override
    public Long confirmedUser(String staffId) {
        return store.confirmedUser(staffId);
    }

    @Override
    public boolean unbindStaff(String staffId) {
        return store.unbindStaff(staffId) > 0;
    }
}
