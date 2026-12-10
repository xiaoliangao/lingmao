package com.lingmao.scm.common.dingtalk;

/** 机器人收不收消息（RFC 035 §3.6，管理后台 › 消息推送 的开关）：系统模块实现，{@link DingTalkStream} 每半分钟问一次 */
public interface DingTalkRobotSwitch {

    boolean robotEnabled();
}
