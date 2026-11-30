package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.llm.VisionClient;
import com.lingmao.scm.common.llm.VisionSettings;
import com.lingmao.scm.module.system.dto.OcrConfigReq;
import com.lingmao.scm.module.system.service.UserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 识别服务的参数（RFC 022 §2）：Key 不改用上次的、Coding Plan 的 Key 不让存、"试一下"认得出图里的数才算通 */
@ExtendWith(MockitoExtension.class)
class OcrSettingsServiceImplTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Mock
    private IntegrationStore store;
    @Mock
    private VisionClient client;
    @Mock
    private UserService userService;
    @InjectMocks
    private OcrSettingsServiceImpl service;

    private IntegrationStore.Row row(String key) {
        return new IntegrationStore.Row(json.readTree("{\"baseUrl\":\"https://dashscope.aliyuncs.com/compatible-mode/v1\",\"model\":\"qwen-vl-max\"}"),
                key, key == null, key == null ? "****" : "****abcd", 1L, null);
    }

    /** 规则：地址去掉末尾的 / 和多写的 /chat/completions；Key 空着用上次存的；上次的解不开要重填；Coding Plan 的 Key 不存 */
    @SuppressWarnings("unchecked")
    @Test
    void save_normalizesAndKeepsKey() {
        when(store.find(IntegrationStore.OCR)).thenReturn(Optional.of(row("sk-old-abcd")));
        service.save(new OcrConfigReq(" https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions/ ", "", " qwen-vl-max "), 1);
        ArgumentCaptor<Map<String, ?>> settings = ArgumentCaptor.forClass(Map.class);
        verify(store).save(eq(IntegrationStore.OCR), settings.capture(), eq("sk-old-abcd"), eq(1L));
        assertThat((Map<String, Object>) settings.getValue()).containsEntry("baseUrl", "https://dashscope.aliyuncs.com/compatible-mode/v1")
                .containsEntry("model", "qwen-vl-max");

        when(store.find(IntegrationStore.OCR)).thenReturn(Optional.of(row(null)));
        assertThatThrownBy(() -> service.save(new OcrConfigReq("https://x/v1", null, "m"), 1))
                .isInstanceOf(BizException.class).hasMessageContaining("解不开");

        assertThatThrownBy(() -> service.save(new OcrConfigReq("https://coding.dashscope.aliyuncs.com/v1", "sk-sp-xxxx", "qwen3.5-plus"), 1))
                .isInstanceOf(BizException.class).hasMessageContaining("Coding Plan");
        verify(store, never()).save(any(), any(), eq("sk-sp-xxxx"), anyLong());
    }

    /** 规则：试一下发一张画着 4 位数的图（不靠字体），模型回的数对得上才算通；对不上说要选能看图的模型 */
    @Test
    void test_needsTheDigitsBack() throws IOException {
        when(store.find(IntegrationStore.OCR)).thenReturn(Optional.of(row("sk-old-abcd")));
        ArgumentCaptor<List<VisionClient.Image>> images = ArgumentCaptor.captor();
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        when(client.ask(any(VisionSettings.class), anyString(), prompt.capture(), images.capture(), any(Duration.class)))
                .thenAnswer(inv -> new VisionClient.Reply("我看不到图片", 10, 5));
        assertThatThrownBy(() -> service.test("7302")).isInstanceOf(BizException.class).hasMessageContaining("视觉模型");
        assertThat(ImageIO.read(new ByteArrayInputStream(images.getValue().getFirst().bytes())).getWidth()).isGreaterThan(300);

        when(client.ask(any(VisionSettings.class), anyString(), anyString(), any(), any(Duration.class)))
                .thenAnswer(inv -> new VisionClient.Reply("4821", 10, 5));
        assertThat(service.test("4821")).contains("通了").contains("qwen-vl-max").contains("4821");
        assertThatThrownBy(() -> service.test("5310")).isInstanceOf(BizException.class).hasMessageContaining("没认出");
    }
}
