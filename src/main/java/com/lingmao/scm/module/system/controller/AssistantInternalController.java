package com.lingmao.scm.module.system.controller;

import com.lingmao.scm.common.result.R;
import com.lingmao.scm.module.system.service.AiModelService;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 给助手服务取模型参数（RFC 022 §7）：管理后台 › AI 功能 里填的地址、Key、助手的模型，助手服务每隔几秒来取一次，
 * 管理员改了不用重启。
 * <p>
 * 不在 /api/ 下：Nginx 只转 /api/、/assistant/，这个地址从外面打不进来，只有 compose 内部网络里的助手能直接调 app:8080。
 * 另外要带 X-Internal-Key（.env 的 ASSISTANT_INTERNAL_KEY，安装、升级脚本生成，app 和助手两边都拿到同一个）；
 * 没配这个值时整个接口当不存在（404）。不进 openapi.json：助手的工具是从那里生成的，也不该让人在接口文档里看到
 */
@Hidden
@RestController
public class AssistantInternalController {

    private final AiModelService aiModelService;
    private final byte[] key;

    public AssistantInternalController(AiModelService aiModelService, @Value("${scm.assistant.internal-key:}") String key) {
        this.aiModelService = aiModelService;
        this.key = key.strip().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 助手的模型参数
     *
     * @param baseUrl OpenAI 兼容接口的地址，到 /v1 为止
     * @param apiKey  Key 的明文（只给助手服务）
     * @param model   助手用的模型名
     * @param mode    external 外部的模型服务 / self-hosted 内网自己部署的
     */
    public record AssistantLlm(String baseUrl, String apiKey, String model, String mode) {

        @Override
        public String toString() {
            return "AssistantLlm[baseUrl=" + baseUrl + ", model=" + model + ", mode=" + mode + "]";   // 不把 Key 打进日志
        }
    }

    @Operation(summary = "助手服务取模型参数（内部用，带 X-Internal-Key）：管理后台没配助手的模型时 data 是 null，助手用 .env 里的")
    @GetMapping("/internal/assistant/llm")
    public ResponseEntity<R<AssistantLlm>> llm(@RequestHeader(value = "X-Internal-Key", required = false) String given) {
        if (key.length == 0) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(R.fail(404, "没有这个地址"));
        }
        if (given == null || !MessageDigest.isEqual(key, given.strip().getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(R.fail(403, "内部接口的 Key 不对"));
        }
        String mode = aiModelService.config().mode();
        return ResponseEntity.ok(R.ok(aiModelService.assistant()
                .map(s -> new AssistantLlm(s.baseUrl(), s.apiKey(), s.model(), mode)).orElse(null)));
    }
}
