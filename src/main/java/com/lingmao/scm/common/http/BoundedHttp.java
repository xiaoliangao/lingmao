package com.lingmao.scm.common.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 外部响应按实际读到的字节计数。超量、到期或提前结束时关闭流，取消后续接收。 */
public final class BoundedHttp {
    public static final int ERROR_BYTES = 64 * 1024;

    private BoundedHttp() { }

    public record Response(int statusCode, String body) { }

    public static final class TooLarge extends IOException {
        public TooLarge() {
            super("外部服务返回的内容过大");
        }
    }

    public static Response send(HttpClient client, HttpRequest request, int maxBytes) throws IOException, InterruptedException {
        return receive(client, request, request.timeout().orElseThrow(), maxBytes, 0,
                (status, sse, body) -> new Response(status, new String(body.readAllBytes(), StandardCharsets.UTF_8)));
    }

    @FunctionalInterface
    public interface Reader<T> {
        T read(int status, boolean sse, InputStream body) throws IOException;
    }

    /** 行上限为正时只把 200 的事件流当作成功，其他响应按较小的错误体上限读。 */
    public static <T> T receive(HttpClient client, HttpRequest request, Duration timeout, int maxBytes, int lineBytes,
                                Reader<T> reader) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            int status = response.statusCode();
            boolean sse = lineBytes > 0 && status == 200 && response.headers().firstValue("Content-Type")
                    .map(type -> "text/event-stream".equalsIgnoreCase(type.split(";", 2)[0].strip())).orElse(false);
            int limit = (lineBytes > 0 ? sse : status == 200) ? maxBytes : ERROR_BYTES;
            if (response.headers().firstValueAsLong("Content-Length").orElse(0) > limit) throw new TooLarge();
            // 请求本身的超时只管到收到响应头。读正文也要计时，错误页和不换行的心跳同样受限。
            FutureTask<T> read = new FutureTask<>(() ->
                    reader.read(status, sse, new LimitedInput(body, limit, lineBytes)));
            Thread.startVirtualThread(read);
            try {
                return read.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                throw new HttpTimeoutException("接收外部响应超时");
            } catch (ExecutionException e) {
                if (e.getCause() instanceof UncheckedIOException io) throw io.getCause();
                if (e.getCause() instanceof IOException io) throw io;
                if (e.getCause() instanceof RuntimeException runtime) throw runtime;
                if (e.getCause() instanceof Error error) throw error;
                throw new IOException("读取外部响应失败");
            } finally {
                read.cancel(true);
            }
        }
    }

    /** 在解码前检查行长，不让 readLine 为一条没有换行符的消息持续扩容。 */
    private static final class LimitedInput extends InputStream {
        private final InputStream input;
        private final int lineLimit;
        private int remaining;
        private int lineSize;

        private LimitedInput(InputStream input, int limit, int lineLimit) {
            this.input = input;
            this.remaining = limit;
            this.lineLimit = lineLimit;
        }

        @Override public int read() throws IOException {
            int value = input.read();
            if (value != -1) {
                if (--remaining < 0) throw new TooLarge();
                if (lineLimit > 0) checkLine(value);
            }
            return value;
        }

        @Override public int read(byte[] buffer, int off, int len) throws IOException {
            int count = input.read(buffer, off, Math.min(len, remaining + 1));
            if (count <= 0) return count;
            if (count > remaining) throw new TooLarge();
            remaining -= count;
            if (lineLimit > 0) {
                for (int i = off; i < off + count; i++) checkLine(buffer[i]);
            }
            return count;
        }

        private void checkLine(int value) throws TooLarge {
            if (value == '\r' || value == '\n') lineSize = 0;
            else if (++lineSize > lineLimit) throw new TooLarge();
        }
    }
}
