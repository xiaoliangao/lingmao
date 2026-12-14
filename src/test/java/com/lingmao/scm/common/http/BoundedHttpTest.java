package com.lingmao.scm.common.http;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BoundedHttpTest {
    @Test
    void chunkedResponseCountsActualBytesIncludingMultibyteText() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                for (int i = 0; i < 3; i++) {
                    exchange.getResponseBody().write("字".getBytes(StandardCharsets.UTF_8));
                    exchange.getResponseBody().flush();
                }
            }
        });
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                    .timeout(Duration.ofSeconds(3)).build();
            assertThat(BoundedHttp.send(client, request, 9).body()).isEqualTo("字字字");
            assertThatThrownBy(() -> BoundedHttp.send(client, request, 8)).isInstanceOf(BoundedHttp.TooLarge.class);
        } finally {
            server.stop(0);
        }
    }
}
