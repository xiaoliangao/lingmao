package com.lingmao.scm.module.robot.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 回私聊一段 markdown（用消息里带的 sessionWebhook） */
@Slf4j
@Component
@RequiredArgsConstructor
class RobotReply {

    private final DingTalkClient client;

    void text(String webhook, String markdown) {
        tryText(webhook, markdown);
    }

    boolean tryText(String webhook, String markdown) {
        try {
            client.replySession(webhook, title(markdown), markdown);
            return true;
        } catch (RuntimeException e) {
            log.warn("dingtalk_robot_reply_failed {}", e.getMessage());
            return false;
        }
    }

    /** 钉钉消息列表里显示的标题：第一行去掉 markdown 记号，最多 20 个字 */
    static String title(String markdown) {
        String first = markdown == null ? "" : markdown.strip().split("\n", 2)[0];
        String plain = first.replaceAll("[#*>`_]", "").replaceAll("\\[([^]]*)]\\([^)]*\\)", "$1").strip();
        if (plain.isEmpty()) {
            return "供应链系统";
        }
        return plain.length() > 20 ? plain.substring(0, 20) + "…" : plain;
    }
}
