package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.llm.VisionClient;
import com.lingmao.scm.common.llm.VisionClient.VisionException;
import com.lingmao.scm.common.llm.VisionSettings;
import com.lingmao.scm.module.system.dto.OcrConfigReq;
import com.lingmao.scm.module.system.dto.OcrConfigVO;
import com.lingmao.scm.module.system.service.OcrSettingsService;
import com.lingmao.scm.module.system.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 识别服务的参数（RFC 022 §2）：sys_integration 的 OCR 行，Key 加密存。
 * 阿里云百炼 Coding Plan 的 Key（sk-sp- 开头、coding.dashscope 的地址）不让存：它的条款只许在编程工具里用，
 * 用在系统后台会被暂停订阅、封 Key（11-30 用户给过一个，查了官方条款）
 */
@Service
@RequiredArgsConstructor
public class OcrSettingsServiceImpl implements OcrSettingsService {

    private final IntegrationStore store;
    private final VisionClient client;
    private final UserService userService;
    private final SecureRandom random = new SecureRandom();

    @Override
    public Optional<VisionSettings> current() {
        return store.find(IntegrationStore.OCR)
                .filter(r -> r.secret() != null && r.text("baseUrl") != null && r.text("model") != null)
                .map(r -> new VisionSettings(r.text("baseUrl"), r.secret(), r.text("model")));
    }

    @Override
    public OcrConfigVO config() {
        return store.find(IntegrationStore.OCR).map(r -> {
            String by = r.updateBy() == null ? null : userService.nicknames(List.of(r.updateBy())).get(r.updateBy());
            boolean ok = r.secret() != null && r.text("baseUrl") != null && r.text("model") != null;
            return new OcrConfigVO(ok, r.text("baseUrl"), r.text("model"), r.secretHint(), r.unreadable(), r.updateTime(), by);
        }).orElse(new OcrConfigVO(false, null, null, null, false, null, null));
    }

    @Override
    public OcrConfigVO save(OcrConfigReq req, long userId) {
        String baseUrl = normalizeBaseUrl(req.baseUrl());
        String model = req.model().strip();
        String key = req.apiKey() == null ? "" : req.apiKey().strip();
        if (key.isEmpty()) {
            Optional<IntegrationStore.Row> old = store.find(IntegrationStore.OCR);
            if (old.isEmpty() || old.get().secret() == null) {
                throw new BizException("填 Key" + (old.map(IntegrationStore.Row::unreadable).orElse(false)
                        ? "：上次存的解不开了（换了服务器或 JWT_SECRET），要重填" : ""));
            }
            key = old.get().secret();
        }
        rejectCodingPlan(baseUrl, key);
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("baseUrl", baseUrl);
        settings.put("model", model);
        store.save(IntegrationStore.OCR, settings, key, userId);
        return config();
    }

    /** 去掉首尾空白、末尾的 /，多写了的 /chat/completions */
    static String normalizeBaseUrl(String raw) {
        String u = raw.strip().replaceAll("/+$", "");
        if (u.endsWith("/chat/completions")) {
            u = u.substring(0, u.length() - "/chat/completions".length()).replaceAll("/+$", "");
        }
        return u;
    }

    /** 百炼 Coding Plan 的 Key 条款上只许在编程工具里用，"禁止以 API 调用的形式用于自定义应用程序后端"：不存，说清楚换什么 */
    static void rejectCodingPlan(String baseUrl, String key) {
        if (key.startsWith("sk-sp-") || baseUrl.toLowerCase(Locale.ROOT).contains("coding.dashscope")) {
            throw new BizException("这是阿里云百炼 Coding Plan 的 Key，阿里云的条款只许在编程工具里用，禁止用在系统后台（会被暂停订阅、封 Key）。"
                    + "请在百炼开通按量付费，用 sk- 开头的 API Key，地址填 https://dashscope.aliyuncs.com/compatible-mode/v1");
        }
    }

    @Override
    public OcrConfigVO clear() {
        store.delete(IntegrationStore.OCR);
        return config();
    }

    @Override
    public String test() {
        return test(String.valueOf(1000 + random.nextInt(9000)));
    }

    /** 图里画 digits（随机的，免得模型蒙对） */
    String test(String digits) {
        VisionSettings s = current().orElseThrow(() -> new BizException("识别服务还没配好：先填地址、Key、模型名并保存"));
        long t0 = System.nanoTime();
        VisionClient.Reply reply;
        try {
            reply = client.ask(s, "你是录入员，照图抄写。", "图里画着一个 4 位数，只回这个数，不要别的字。",
                    List.of(new VisionClient.Image("image/png", digitsPng(digits))), Duration.ofSeconds(60));
        } catch (VisionException e) {
            throw new BizException("没通：" + e.getMessage());
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        String said = reply.text().strip();
        if (!said.replaceAll("\\D", "").contains(digits)) {
            throw new BizException("模型回话了，但没认出图里的数（图里是 " + digits + "，它说「" + (said.length() > 60 ? said.substring(0, 60) + "…" : said)
                    + "」）。确认模型名是能看图的视觉模型，如 qwen-vl-max、qwen3-vl-plus");
        }
        return "通了：" + s.model() + " 认出了图里的 " + digits + "，用时 " + String.format(Locale.ROOT, "%.1f", ms / 1000.0) + " 秒";
    }

    /** 白底黑字的七段数码，用方块画，不依赖服务器上有没有字体 */
    static byte[] digitsPng(String digits) {
        // 七段：a 上、b 右上、c 右下、d 下、e 左下、f 左上、g 中
        String[] segs = {"abcdef", "bc", "abged", "abgcd", "fgbc", "afgcd", "afgedc", "abc", "abcdefg", "abcdfg"};
        int w = 60;
        int h = 110;
        int t = 12;
        int gap = 30;
        BufferedImage img = new BufferedImage(40 + digits.length() * (w + gap), 170, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.setColor(Color.BLACK);
        for (int i = 0; i < digits.length(); i++) {
            int x = 30 + i * (w + gap);
            int y = 30;
            for (char seg : segs[digits.charAt(i) - '0'].toCharArray()) {
                switch (seg) {
                    case 'a' -> g.fillRect(x, y, w, t);
                    case 'b' -> g.fillRect(x + w - t, y, t, h / 2);
                    case 'c' -> g.fillRect(x + w - t, y + h / 2, t, h / 2);
                    case 'd' -> g.fillRect(x, y + h - t, w, t);
                    case 'e' -> g.fillRect(x, y + h / 2, t, h / 2);
                    case 'f' -> g.fillRect(x, y, t, h / 2);
                    default -> g.fillRect(x, y + h / 2 - t / 2, w, t);
                }
            }
        }
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(img, "png", out);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }
}
