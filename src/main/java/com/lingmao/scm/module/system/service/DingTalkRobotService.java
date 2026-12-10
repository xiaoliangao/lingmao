package com.lingmao.scm.module.system.service;

import com.lingmao.scm.module.system.dto.RobotSettingsReq;
import com.lingmao.scm.module.system.dto.RobotSettingsVO;

/** 钉钉机器人的设置（RFC 035 §3.6）：开关、AI 卡片模板、连接状态 */
public interface DingTalkRobotService {

    RobotSettingsVO settings();

    RobotSettingsVO save(RobotSettingsReq req);

    /** 机器人开着、钉钉配好了 */
    boolean enabled();

    /** AI 卡片模板 ID；空字符串是不用卡片 */
    String cardTemplateId();

    /** 钉钉应用的参数刚保存或清掉：Stream 连接马上换成新的（或者停下），不等半分钟 */
    void settingsChanged();
}
