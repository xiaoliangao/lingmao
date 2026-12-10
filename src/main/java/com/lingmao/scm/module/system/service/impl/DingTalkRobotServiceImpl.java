package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkClient;
import com.lingmao.scm.common.dingtalk.DingTalkRobotSwitch;
import com.lingmao.scm.common.dingtalk.DingTalkStream;
import com.lingmao.scm.module.system.dto.RobotSettingsReq;
import com.lingmao.scm.module.system.dto.RobotSettingsVO;
import com.lingmao.scm.module.system.service.DingTalkRobotService;
import com.lingmao.scm.module.system.service.SysConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 机器人设置存在 sys_config 的 dingtalk.robot（V81）：{"enabled": false, "cardTemplateId": "…"}。
 * 也是 {@link DingTalkRobotSwitch}：Stream 连接每半分钟问一次开没开，保存时叫它马上看一遍
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DingTalkRobotServiceImpl implements DingTalkRobotService, DingTalkRobotSwitch {

    static final String KEY = "dingtalk.robot";

    private final SysConfigService config;
    private final DingTalkClient client;
    private final DingTalkStream stream;
    private final DingTalkSelfBind selfBind;
    private final JsonMapper json;

    @Override
    public RobotSettingsVO settings() {
        JsonNode v = read();
        DingTalkStream.Status s = stream.status();
        return new RobotSettingsVO(v.path("enabled").asBoolean(false), v.path("cardTemplateId").asString(""), client.configured(),
                s.state(), s.error(), s.since(), s.lastMessageAt(), selfBind.confirmedCount());
    }

    @Override
    public RobotSettingsVO save(RobotSettingsReq req) {
        JsonNode old = read();
        ObjectNode v = old instanceof ObjectNode o ? o.deepCopy() : json.createObjectNode();
        v.put("enabled", req.enabled());
        v.put("cardTemplateId", req.cardTemplateId() == null ? "" : req.cardTemplateId().strip());
        config.put(KEY, json.writeValueAsString(v));
        stream.nudge();
        return settings();
    }

    @Override
    public void settingsChanged() {
        stream.nudge();
    }

    @Override
    public boolean enabled() {
        return robotEnabled() && client.configured();
    }

    @Override
    public boolean robotEnabled() {
        return read().path("enabled").asBoolean(false);
    }

    @Override
    public String cardTemplateId() {
        return read().path("cardTemplateId").asString("").strip();
    }

    /** 读不出来按关（这个开关是"开了才收消息"，出错时不能变成开着） */
    private JsonNode read() {
        try {
            String raw = config.get(KEY);
            return raw == null ? json.createObjectNode() : json.readTree(raw);
        } catch (RuntimeException e) {
            log.warn("读钉钉机器人设置出错，按关处理: {}", e.getClass().getSimpleName());
            return json.createObjectNode();
        }
    }
}
