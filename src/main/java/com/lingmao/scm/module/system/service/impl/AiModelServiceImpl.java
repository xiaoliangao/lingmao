package com.lingmao.scm.module.system.service.impl;

import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.common.llm.VisionClient;
import com.lingmao.scm.common.llm.VisionClient.VisionException;
import com.lingmao.scm.common.llm.VisionSettings;
import com.lingmao.scm.module.system.dto.AiModelReq;
import com.lingmao.scm.module.system.dto.AiModelVO;
import com.lingmao.scm.module.system.service.AiModelService;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * AI 功能用的模型服务（RFC 022 §7）：sys_integration 的 AI 行，Key 加密存；助手和对账单识别共用地址、Key，模型名分开。
 * 阿里云百炼 Coding Plan 的 Key（sk-sp- 开头、coding.dashscope 的地址）不让存：它的条款只许在编程工具里用，
 * 用在系统后台会被暂停订阅、封 Key（11-30 用户给过一个，查了官方条款）
 */
@Service
@RequiredArgsConstructor
public class AiModelServiceImpl implements AiModelService {

    private final IntegrationStore store;
    private final VisionClient client;
    private final UserService userService;
    private final SecureRandom random = new SecureRandom();

    @Override
    public Optional<VisionSettings> vision() {
        return settings("visionModel");
    }

    @Override
    public Optional<VisionSettings> assistant() {
        return settings("assistantModel");
    }

    private Optional<VisionSettings> settings(String modelField) {
        return store.find(IntegrationStore.AI)
                .filter(r -> r.secret() != null && r.text("baseUrl") != null && r.text(modelField) != null)
                .map(r -> new VisionSettings(r.text("baseUrl"), r.secret(), r.text(modelField)));
    }

    @Override
    public AiModelVO config() {
        return store.find(IntegrationStore.AI).map(r -> {
            String by = r.updateBy() == null ? null : userService.nicknames(List.of(r.updateBy())).get(r.updateBy());
            boolean keyOk = r.secret() != null && r.text("baseUrl") != null;
            return new AiModelVO(keyOk && r.text("assistantModel") != null, keyOk && r.text("visionModel") != null, r.text("baseUrl"),
                    r.text("assistantModel"), r.text("visionModel"), mode(r.text("baseUrl")), r.secretHint(), r.unreadable(),
                    r.updateTime(), by);
        }).orElse(new AiModelVO(false, false, null, null, null, null, null, false, null, null));
    }

    @Override
    public AiModelVO save(AiModelReq req, long userId) {
        String baseUrl = normalizeBaseUrl(req.baseUrl());
        String assistantModel = blankToNull(req.assistantModel());
        String visionModel = blankToNull(req.visionModel());
        if (assistantModel == null && visionModel == null) {
            throw new BizException("助手用的模型、识别用的模型至少填一个");
        }
        String key = req.apiKey() == null ? "" : req.apiKey().strip();
        if (key.isEmpty()) {
            Optional<IntegrationStore.Row> old = store.find(IntegrationStore.AI);
            if (old.isEmpty() || old.get().secret() == null) {
                throw new BizException("填 Key" + (old.map(IntegrationStore.Row::unreadable).orElse(false)
                        ? "：上次存的解不开了（换了服务器或 JWT_SECRET），要重填" : ""));
            }
            key = old.get().secret();
        }
        rejectCodingPlan(baseUrl, key);
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("baseUrl", baseUrl);
        if (assistantModel != null) {
            settings.put("assistantModel", assistantModel);
        }
        if (visionModel != null) {
            settings.put("visionModel", visionModel);
        }
        store.save(IntegrationStore.AI, settings, key, userId);
        return config();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /**
     * 数据去哪：地址是 localhost、内网 IP、不带点的主机名（同一台机器上 docker 里的服务）、.local / .internal / .lan 结尾的，
     * 算内网自己部署的；其余一律算外部（说"数据出公司"宁可多说）
     */
    static String mode(String baseUrl) {
        if (baseUrl == null) {
            return null;
        }
        String host;
        try {
            host = java.net.URI.create(baseUrl).getHost();
        } catch (IllegalArgumentException e) {
            return "external";
        }
        if (host == null) {
            return "external";
        }
        host = host.toLowerCase(Locale.ROOT).replaceAll("^\\[|]$", "");
        boolean internal = host.equals("localhost") || (!host.contains(".") && !host.contains(":"))
                || host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".lan")
                || host.matches("127(\\.\\d+){3}|10(\\.\\d+){3}|192\\.168(\\.\\d+){2}|172\\.(1[6-9]|2\\d|3[01])(\\.\\d+){2}")
                || host.equals("::1") || host.matches("f[cd][0-9a-f]{2}:.*");
        return internal ? "self-hosted" : "external";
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
    public AiModelVO clear() {
        store.delete(IntegrationStore.AI);
        return config();
    }

    @Override
    public String test() {
        return test(String.valueOf(1000 + random.nextInt(9000)));
    }

    /** 填了哪个模型试哪个；识别的图里画 digits（随机的，免得模型蒙对） */
    String test(String digits) {
        Optional<VisionSettings> chat = assistant();
        Optional<VisionSettings> vision = vision();
        if (chat.isEmpty() && vision.isEmpty()) {
            throw new BizException("模型服务还没配好：先填地址、Key、模型名并保存");
        }
        List<String> ok = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        chat.ifPresent(s -> {
            try {
                ok.add("助手的 " + testChat(s));
            } catch (BizException e) {
                failed.add("助手的模型没通：" + e.getMessage());
            }
        });
        vision.ifPresent(s -> {
            try {
                ok.add("识别的 " + testVision(s, digits));
            } catch (BizException e) {
                failed.add("识别的模型没通：" + e.getMessage());
            }
        });
        if (!failed.isEmpty()) {
            throw new BizException(String.join("；", failed) + (ok.isEmpty() ? "" : "。" + String.join("；", ok)));
        }
        return "通了：" + String.join("；", ok);
    }

    /** 问一句话，回了字就算通（会不会调工具要在助手里实际问才知道） */
    private String testChat(VisionSettings s) {
        long t0 = System.nanoTime();
        try {
            client.ask(s, "你是测试助手。", "只回两个字：通了", List.of(), Duration.ofSeconds(60));
        } catch (VisionException e) {
            throw new BizException(e.getMessage());
        }
        return s.model() + " 回话了，用时 " + seconds(t0);
    }

    private String testVision(VisionSettings s, String digits) {
        long t0 = System.nanoTime();
        VisionClient.Reply reply;
        try {
            reply = client.ask(s, "你是录入员，照图抄写。", "图里画着一个 4 位数，只回这个数，不要别的字。",
                    List.of(new VisionClient.Image("image/png", digitsPng(digits))), Duration.ofSeconds(60));
        } catch (VisionException e) {
            throw new BizException(e.getMessage());
        }
        String said = reply.text().strip();
        if (!said.replaceAll("\\D", "").contains(digits)) {
            throw new BizException("模型回话了，但没认出图里的数（图里是 " + digits + "，它说「" + (said.length() > 60 ? said.substring(0, 60) + "…" : said)
                    + "」）。确认是能看图的视觉模型，如 qwen-vl-max、qwen3-vl-plus");
        }
        return s.model() + " 认出了图里的 " + digits + "，用时 " + seconds(t0);
    }

    private static String seconds(long t0) {
        return String.format(Locale.ROOT, "%.1f", (System.nanoTime() - t0) / 1e9) + " 秒";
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
