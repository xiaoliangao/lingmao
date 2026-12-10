package com.lingmao.scm.common.dingtalk;

import tools.jackson.databind.JsonNode;

/**
 * 机器人收到的消息交给谁（RFC 035 §3.1）：业务模块实现（module.robot），{@link DingTalkStream} 收到就调。
 * 在单独的线程里调，可以慢（转助手要几十秒）；抛出来的异常只记日志
 */
public interface DingTalkInbound {

    /** message 是钉钉推来的机器人消息（conversationType、senderStaffId、senderNick、text.content、sessionWebhook……） */
    void onBotMessage(JsonNode message);

    /** 同时在处理的太多，这一条不处理了：回一句话就行，要快 */
    default void onBusy(JsonNode message) {
    }
}
