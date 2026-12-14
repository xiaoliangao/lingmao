package com.lingmao.scm.common.dingtalk;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** 钉钉 Stream 的帧（RFC 035 §3.1）：ping 原样回，消息先回 ACK 再处理，同一条只处理一次，disconnect 重连 */
class DingTalkStreamTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @SuppressWarnings("unchecked")
    private final DingTalkStream stream = new DingTalkStream(mock(DingTalkClient.class), mock(DingTalkSettingsSource.class),
            mock(ObjectProvider.class), mock(ObjectProvider.class), json, Clock.systemDefaultZone());

    @Test
    void fragmentedMessagesAreBoundedInBytesAndAbortConnection() {
        WebSocket socket = mock(WebSocket.class);
        var connection = stream.new Connection();
        connection.onOpen(socket);
        connection.onText(socket, "字".repeat(DingTalkStream.MAX_MESSAGE_BYTES / 3), false);
        connection.onText(socket, "xx", false);
        verify(socket, never()).abort();
        connection.onText(socket, "x", true);
        verify(socket).abort();

        WebSocket binary = mock(WebSocket.class);
        var other = stream.new Connection();
        other.onOpen(binary);
        other.onBinary(binary, ByteBuffer.allocate(DingTalkStream.MAX_MESSAGE_BYTES), true);
        other.onBinary(binary, ByteBuffer.allocate(DingTalkStream.MAX_MESSAGE_BYTES), false);
        verify(binary, never()).abort();
        other.onBinary(binary, ByteBuffer.allocate(1), true);
        verify(binary).abort();
    }

    @Test
    void pingIsEchoed() {
        String ack = stream.onFrame("""
                {"specVersion":"1.0","type":"SYSTEM","headers":{"topic":"ping","messageId":"m1","contentType":"application/json"},
                 "data":"{\\"opaque\\":\\"abc\\"}"}""", m -> { }, () -> { });
        JsonNode a = json.readTree(ack);
        assertThat(a.path("code").asInt()).isEqualTo(200);
        assertThat(a.path("headers").path("messageId").asString()).isEqualTo("m1");
        assertThat(a.path("data").asString()).isEqualTo("{\"opaque\":\"abc\"}");
    }

    @Test
    void botMessageAckedAndHandledOnce() {
        List<JsonNode> got = new ArrayList<>();
        String frame = """
                {"specVersion":"1.0","type":"CALLBACK","headers":{"topic":"/v1.0/im/bot/messages/get","messageId":"m2"},
                 "data":"{\\"msgId\\":\\"x1\\",\\"conversationType\\":\\"1\\",\\"text\\":{\\"content\\":\\"待审\\"}}"}""";
        String ack = stream.onFrame(frame, got::add, () -> { });
        stream.onFrame(frame, got::add, () -> { });

        JsonNode a = json.readTree(ack);
        assertThat(a.path("headers").path("messageId").asString()).isEqualTo("m2");
        assertThat(a.path("data").asString()).isEqualTo("{\"response\":null}");
        assertThat(got).hasSize(1);
        assertThat(got.getFirst().path("text").path("content").asString()).isEqualTo("待审");
        assertThat(stream.status().lastMessageAt()).isNotNull();
    }

    @Test
    void disconnectReconnects() {
        boolean[] reconnect = {false};
        String ack = stream.onFrame("{\"type\":\"SYSTEM\",\"headers\":{\"topic\":\"disconnect\"},\"data\":\"{}\"}", m -> { },
                () -> reconnect[0] = true);
        assertThat(ack).isNull();
        assertThat(reconnect[0]).isTrue();
        assertThat(stream.onFrame("not json", m -> { }, () -> { })).isNull();
    }
}
