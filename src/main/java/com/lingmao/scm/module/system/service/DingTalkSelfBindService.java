package com.lingmao.scm.module.system.service;

import com.lingmao.scm.module.system.dto.DingTalkBindCodeVO;
import com.lingmao.scm.module.system.dto.MyDingTalkVO;

/**
 * 本人确认绑定钉钉（RFC 035 §3.2）：系统里拿 6 位数字，钉钉里发给机器人。机器人问数、审单只认这样绑的（CONFIRMED）
 */
public interface DingTalkSelfBindService {

    /** 我的绑定 */
    MyDingTalkVO mine(long userId);

    /** 换一个 6 位数字（10 分钟）；机器人没开 → 1000 */
    DingTalkBindCodeVO issueCode(long userId);

    /** 自己解绑（不管是怎么对上的；以后发通知时可能又按名字对上，但机器人不再认） */
    void unbind(long userId);

    /**
     * 钉钉里发来 6 位数字（staffId 是钉钉推来的发消息的人）：对上了返回回给他的话；
     * 数字不对、过期、试太多次、账号停用 → BizException（原因给他看）
     */
    String confirm(String staffId, String nick, String code);

    /** 本人确认绑到这个钉钉号、现在还能用的账号；没有是 null */
    Long confirmedUser(String staffId);

    /** 钉钉里回「解绑」：解开了返回 true */
    boolean unbindStaff(String staffId);
}
