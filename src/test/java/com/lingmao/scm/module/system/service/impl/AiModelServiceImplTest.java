package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.llm.VisionClient;
import com.lingmao.scm.common.llm.VisionSettings;
import com.lingmao.scm.module.system.dto.AiModelReq;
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
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 识别服务的参数（RFC 022 §2）：Key 不改用上次的、Coding Plan 的 Key 不让存、"试一下"认得出图里的数才算通 */
@ExtendWith(MockitoExtension.class)
class AiModelServiceImplTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Mock
    private IntegrationStore store;
    @Mock
    private VisionClient client;
    @Mock
    private UserService userService;
    @InjectMocks
    private AiModelServiceImpl service;

    private IntegrationStore.Row row(String key, String settings) {
        return new IntegrationStore.Row(json.readTree(settings), key, key == null, key == null ? "****" : "****abcd", 1L, null);
    }

    private IntegrationStore.Row row(String key) {
        return row(key, "{\"baseUrl\":\"https://dashscope.aliyuncs.com/compatible-mode/v1\",\"assistantModel\":\"qwen-plus\",\"visionModel\":\"qwen-vl-max\"}");
    }

    /**
     * 规则（RFC 022 §7）：一个地址、一个 Key，助手和识别的模型分开存，至少填一个；地址去掉末尾的 / 和多写的 /chat/completions；
     * Key 空着用上次存的；上次的解不开要重填；Coding Plan 的 Key 不存
     */
    @SuppressWarnings("unchecked")
    @Test
    void save_normalizesAndKeepsKey() {
        when(store.find(IntegrationStore.AI)).thenReturn(Optional.of(row("sk-old-abcd")));
        service.save(new AiModelReq(" https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions/ ", "", " qwen-plus ", " qwen-vl-max "), 1);
        ArgumentCaptor<Map<String, ?>> settings = ArgumentCaptor.forClass(Map.class);
        verify(store).save(eq(IntegrationStore.AI), settings.capture(), eq("sk-old-abcd"), eq(1L));
        assertThat((Map<String, Object>) settings.getValue()).containsEntry("baseUrl", "https://dashscope.aliyuncs.com/compatible-mode/v1")
                .containsEntry("assistantModel", "qwen-plus").containsEntry("visionModel", "qwen-vl-max");

        service.save(new AiModelReq("https://x/v1", "sk-new", null, "qwen-vl-max"), 1);
        verify(store).save(eq(IntegrationStore.AI), settings.capture(), eq("sk-new"), eq(1L));
        assertThat((Map<String, Object>) settings.getValue()).doesNotContainKey("assistantModel");

        assertThatThrownBy(() -> service.save(new AiModelReq("https://x/v1", "sk-new", " ", null), 1))
                .isInstanceOf(BizException.class).hasMessageContaining("至少填一个");

        when(store.find(IntegrationStore.AI)).thenReturn(Optional.of(row(null)));
        assertThatThrownBy(() -> service.save(new AiModelReq("https://x/v1", null, "m", null), 1))
                .isInstanceOf(BizException.class).hasMessageContaining("解不开");

        assertThatThrownBy(() -> service.save(new AiModelReq("https://coding.dashscope.aliyuncs.com/v1", "sk-sp-xxxx", "qwen3.5-plus", null), 1))
                .isInstanceOf(BizException.class).hasMessageContaining("Coding Plan");
        verify(store, never()).save(any(), any(), eq("sk-sp-xxxx"), anyLong());
    }

    /** 规则：助手、识别各取各的模型名，地址、Key 同一套；没填的那个是空；Key 解不开两个都是空 */
    @Test
    void assistantAndVision_shareKey() {
        when(store.find(IntegrationStore.AI)).thenReturn(Optional.of(row("sk-old-abcd")));
        assertThat(service.assistant()).get().satisfies(s -> {
            assertThat(s.model()).isEqualTo("qwen-plus");
            assertThat(s.apiKey()).isEqualTo("sk-old-abcd");
        });
        assertThat(service.vision()).get().extracting(VisionSettings::model).isEqualTo("qwen-vl-max");

        when(store.find(IntegrationStore.AI)).thenReturn(Optional.of(row("sk-old-abcd", "{\"baseUrl\":\"https://x/v1\",\"visionModel\":\"v\"}")));
        assertThat(service.assistant()).isEmpty();
        assertThat(service.config()).satisfies(c -> {
            assertThat(c.assistantReady()).isFalse();
            assertThat(c.visionReady()).isTrue();
        });

        when(store.find(IntegrationStore.AI)).thenReturn(Optional.of(row(null)));
        assertThat(service.assistant()).isEmpty();
        assertThat(service.vision()).isEmpty();
    }

    /** 规则：数据去哪——内网 IP、localhost、不带点的主机名算自己部署的，其余都算外部 */
    @Test
    void mode_externalUnlessClearlyInternal() {
        assertThat(AiModelServiceImpl.mode("https://dashscope.aliyuncs.com/compatible-mode/v1")).isEqualTo("external");
        assertThat(AiModelServiceImpl.mode("http://192.168.1.20:8000/v1")).isEqualTo("self-hosted");
        assertThat(AiModelServiceImpl.mode("http://172.20.0.5/v1")).isEqualTo("self-hosted");
        assertThat(AiModelServiceImpl.mode("http://172.40.0.5/v1")).isEqualTo("external");
        assertThat(AiModelServiceImpl.mode("http://ollama:11434/v1")).isEqualTo("self-hosted");
        assertThat(AiModelServiceImpl.mode("http://localhost:11434/v1")).isEqualTo("self-hosted");
        assertThat(AiModelServiceImpl.mode(null)).isNull();
    }

    /**
     * 规则：试一下——助手的模型问一句话，识别的模型发一张画着 4 位数的图（不靠字体），回的数对得上才算通；
     * 有一个不通就报错，说是哪个不通，通了的也说
     */
    @Test
    void test_triesBothModels() throws IOException {
        when(store.find(IntegrationStore.AI)).thenReturn(Optional.of(row("sk-old-abcd")));
        ArgumentCaptor<List<VisionClient.Image>> images = ArgumentCaptor.captor();
        when(client.ask(argThat(s -> s != null && s.model().equals("qwen-plus")), anyString(), anyString(), any(), any(Duration.class)))
                .thenAnswer(inv -> new VisionClient.Reply("通了", 10, 2));
        when(client.ask(argThat(s -> s != null && s.model().equals("qwen-vl-max")), anyString(), anyString(), images.capture(), any(Duration.class)))
                .thenAnswer(inv -> new VisionClient.Reply("我看不到图片", 10, 5));
        assertThatThrownBy(() -> service.test("7302")).isInstanceOf(BizException.class)
                .hasMessageContaining("识别的模型没通").hasMessageContaining("视觉模型").hasMessageContaining("助手的 qwen-plus 回话了");
        assertThat(ImageIO.read(new ByteArrayInputStream(images.getValue().getFirst().bytes())).getWidth()).isGreaterThan(300);

        when(client.ask(argThat(s -> s != null && s.model().equals("qwen-vl-max")), anyString(), anyString(), any(), any(Duration.class)))
                .thenAnswer(inv -> new VisionClient.Reply("4821", 10, 5));
        assertThat(service.test("4821")).startsWith("通了").contains("qwen-plus").contains("qwen-vl-max").contains("4821");
        assertThatThrownBy(() -> service.test("5310")).isInstanceOf(BizException.class).hasMessageContaining("没认出").hasMessageNotContaining("4821");
    }
}
