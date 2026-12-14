package com.lingmao.scm.module.techpack.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.file.FileUrlSigner;
import com.lingmao.scm.common.llm.TableRecognizer;
import com.lingmao.scm.common.llm.VisionClient;
import com.lingmao.scm.common.llm.VisionSettings;
import com.lingmao.scm.module.biz.dto.AttachmentReq;
import com.lingmao.scm.module.system.service.AiModelService;
import com.lingmao.scm.module.system.service.AiSwitchService;
import com.lingmao.scm.module.system.service.FileService;
import com.lingmao.scm.module.system.service.UploadCatalog;
import com.lingmao.scm.module.techpack.dto.BomRecognizeReq;
import com.lingmao.scm.module.techpack.entity.BomOcrTask;
import com.lingmao.scm.module.techpack.mapper.BomOcrTaskMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class BomRecognitionTest {
    @Test
    void upstreamErrorsAndInvalidModelTextArePrivate(CapturedOutput output) throws Exception {
        String marker = "PRIVATE-6dc624-BOM";
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var calls = new AtomicInteger();
        server.createContext("/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                boolean failed = calls.getAndIncrement() == 0;
                String body = failed ? "{\"error\":{\"message\":\"" + marker + "\"}}"
                        : "{\"choices\":[{\"message\":{\"content\":\"" + marker + "\"}}]}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(failed ? 503 : 200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var json = JsonMapper.builder().build();
            var recognizer = spy(new BomRecognizer(mock(FileService.class), new VisionClient(json), json));
            var page = new TableRecognizer.Page("照片 1", new VisionClient.Image("image/png", new byte[]{1}), null);
            doReturn(List.of(page)).when(recognizer).pages(any());
            var catalog = mock(UploadCatalog.class);
            doAnswer(c -> { c.getArgument(1, Runnable.class).run(); return null; }).when(catalog).saveWithReferences(any(), any());
            var tasks = mock(BomOcrTaskMapper.class);
            var models = mock(AiModelService.class);
            var enabled = mock(AiSwitchService.class);
            when(enabled.enabled()).thenReturn(true);
            when(models.vision()).thenReturn(Optional.of(new VisionSettings(
                    "http://127.0.0.1:" + server.getAddress().getPort(), "test", "test")));
            var service = new BomRecognition(tasks, models, enabled, catalog, mock(FileUrlSigner.class), recognizer, Clock.systemUTC());
            var req = new BomRecognizeReq(List.of(new AttachmentReq()));
            for (String hint : List.of("暂时不可用", "不是表格")) {
                assertThatThrownBy(() -> service.recognize(1L, req)).isInstanceOf(BizException.class)
                        .hasMessageContaining("照片 1").hasMessageContaining(hint).hasMessageNotContaining(marker);
            }
            var saved = ArgumentCaptor.forClass(BomOcrTask.class);
            verify(tasks, times(2)).insert(saved.capture());
            assertThat(saved.getAllValues()).allSatisfy(task -> {
                assertThat(task.getStatus()).isEqualTo(BomOcrTask.FAILED);
                assertThat(task.getResult()).isNull();
                assertThat(task.getError()).contains("照片 1").doesNotContain(marker);
            });
            assertThat(output.getAll()).doesNotContain(marker);
        } finally {
            server.stop(0);
        }
    }
}
