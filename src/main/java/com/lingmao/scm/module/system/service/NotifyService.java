package com.lingmao.scm.module.system.service;

import com.lingmao.scm.common.page.PageResult;
import com.lingmao.scm.module.system.dto.DingTalkConfigReq;
import com.lingmao.scm.module.system.dto.DingTalkConfigVO;
import com.lingmao.scm.module.system.dto.NotifyEvent;
import com.lingmao.scm.module.system.dto.NotifyMessageQuery;
import com.lingmao.scm.module.system.dto.NotifyMessageRow;
import com.lingmao.scm.module.system.dto.NotifySettingsVO;

import java.util.List;

/**
 * 钉钉推送（甲方 11-27 答 Q65，RFC 019 §4，架构 §14.3）。
 * <p>
 * 业务在自己的事务里调 {@link #send}：只往 sys_outbox 插一行（同一个事务，业务回滚了消息也没有），
 * 后台任务（DingTalkMessageHandler）再去发，失败按发件箱的规则重试。钉钉没配好、这种消息没开时什么都不插。
 */
public interface NotifyService {

    /** 这种消息现在发不发：钉钉配好了、而且管理员没关掉这种 */
    boolean enabled(NotifyEvent event);

    /**
     * 给一个人发一条。同一个 dedupeKey 只发一次（重试、重复调用都不会多发）。
     *
     * @param markdown 正文（钉钉的 markdown，几行就行）
     * @param path     点"打开"去系统的哪一页，如 /mobile-todo/12?type=ORDER；没配外网地址时不带按钮
     */
    void send(NotifyEvent event, long userId, String dedupeKey, String title, String markdown, String path);

    /**
     * 这些人里已经对上钉钉里的人的（还能用的内部账号）。发给一批候选人的通知（待你审核）先过一遍：
     * 没对上的不发，免得每张单都给超级管理员这种不在钉钉里的账号记一条"找不到收件人"（和货期预警一样，agy T-e19e38 #7）
     */
    List<Long> onDingTalk(List<Long> userIds);

    NotifySettingsVO settings();

    NotifySettingsVO setEvents(List<NotifyEvent> events);

    PageResult<NotifyMessageRow> messages(NotifyMessageQuery query);

    /** 发失败的那条重发（重试次数清零） */
    void retry(long id);

    /** 钉钉应用现在用的参数（RFC 022 §3）：Secret 只回后 4 位 */
    DingTalkConfigVO dingTalkConfig();

    /** 管理后台保存钉钉应用的参数：先拿去钉钉取一次 token，不认的报 1000（钉钉的原话）；立刻生效 */
    DingTalkConfigVO saveDingTalk(DingTalkConfigReq req, long userId);

    /** 清掉管理后台填的，回到部署配置里的（没有就是没配） */
    DingTalkConfigVO clearDingTalk();

    /** 给自己发一条测试消息，当场发、不进发件箱：配好以后试一下通不通。不通的报钉钉的原话；返回"已发到 xx 的钉钉" */
    String test(long userId);
}
