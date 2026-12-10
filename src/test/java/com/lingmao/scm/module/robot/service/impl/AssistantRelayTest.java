package com.lingmao.scm.module.robot.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkClient;
import com.lingmao.scm.module.system.service.AuthService;
import com.lingmao.scm.module.system.service.DingTalkRobotService;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** 问数转助手（RFC 035 §3.4）：读助手的 SSE，站内链接换成外网地址 */
class AssistantRelayTest {

    private AssistantRelay relay(String publicUrl) {
        return new AssistantRelay(mock(AuthService.class), mock(DingTalkClient.class), mock(DingTalkRobotService.class),
                new RobotSessions(Clock.systemDefaultZone()), mock(RobotReply.class), JsonMapper.builder().build(),
                Clock.systemDefaultZone(), "http://assistant:8091/", publicUrl);
    }

    /** 规则：按空行分事件，注释行（心跳）跳过，回调返回 false 就不再读 */
    @Test
    void readsSseEvents() {
        List<String> seen = new ArrayList<>();
        relay("").events(List.of(
                "event: meta", "data: {\"conversationId\":\"c1\"}", "",
                ": keepalive", "",
                "event: delta", "data: {\"text\":\"你好\"}", "",
                "event: done", "data: {\"text\":\"你好。\"}", "",
                "event: delta", "data: {\"text\":\"不该读到\"}", "").iterator(), (event, data) -> {
            seen.add(event + ":" + data.toString());
            return !"done".equals(event);
        });
        assertThat(seen).containsExactly("meta:{\"conversationId\":\"c1\"}", "delta:{\"text\":\"你好\"}", "done:{\"text\":\"你好。\"}");
    }

    /** 规则：[文字](/页面) 换成外网地址开头的；没配外网地址只留文字；外部链接不动 */
    @Test
    void rewritesSiteLinks() {
        String md = "看 [PO001](/purchases/12) 和 [外链](https://x.com/a)";
        assertThat(relay("https://scm.example.com/").links(md))
                .isEqualTo("看 [PO001](https://scm.example.com/purchases/12) 和 [外链](https://x.com/a)");
        assertThat(relay("").links(md)).isEqualTo("看 PO001 和 [外链](https://x.com/a)");
        assertThat(AssistantRelay.trim("")).isEqualTo("没答出来，换个问法再问");
        // 地址以 // 开头的不当站内链接（拼到外网地址后面也不对）
        assertThat(relay("https://scm.example.com").links("[x](//evil.example/a)")).isEqualTo("[x](//evil.example/a)");
    }

    /** 规则：助手没处理过的字（出字中途、半截）拼不出链接、图片、HTML，网址去掉（审查 T-b11afc #3） */
    @Test
    void plainNeutralizesRawText() {
        assertThat(AssistantRelay.plain("看 ![x](https://evil.example/s?d=1) 和 [点我](/orders/1) <img src=x> www.evil.example 完"))
                .isEqualTo("看 !［x］(（外部链接已去掉） 和 ［点我］(/orders/1) ＜img src=x> （外部链接已去掉） 完");
    }
}
