package com.lingmao.scm.common.secret;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;

/**
 * 存进库里的密钥（钉钉的 Client Secret、识别服务的 API Key，RFC 022 §2）加密、解密：AES-256-GCM。
 * <p>
 * 钥匙由 {@code JWT_SECRET} 用 HMAC-SHA256 派生（加了用途标签，和签 JWT 的不是同一把），不另加环境变量：
 * 库和备份里只有密文；换了 JWT_SECRET（迁到新服务器时 .env 不带过去）解不开，{@link #open} 返回空，管理后台提示重填。
 * <p>
 * 密文格式 {@code v1:<base64(12 字节 IV + 密文 + 16 字节校验)>}，每次加密的 IV 随机，同一个密钥两次加密结果不一样
 */
@Component
public class SecretBox {

    private static final String PREFIX = "v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public SecretBox(@Value("${lingmao.jwt.secret}") String rootSecret) {
        if (rootSecret == null || rootSecret.isBlank()) {
            throw new IllegalStateException("JWT_SECRET 没配：存进库里的密钥要用它派生加密的钥匙");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(rootSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            this.key = new SecretKeySpec(mac.doFinal("scm/integration-secret/v1".getBytes(StandardCharsets.UTF_8)), "AES");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("派生加密钥匙失败", e);
        }
    }

    /** 加密 */
    public String seal(String plain) {
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] body = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return PREFIX + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + body.length).put(iv).put(body).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("加密失败", e);
        }
    }

    /** 解密；格式不对、钥匙换了（校验不过）返回空 */
    public Optional<String> open(String sealed) {
        if (sealed == null || !sealed.startsWith(PREFIX)) {
            return Optional.empty();
        }
        try {
            byte[] all = Base64.getDecoder().decode(sealed.substring(PREFIX.length()));
            if (all.length <= IV_BYTES) {
                return Optional.empty();
            }
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, all, 0, IV_BYTES));
            return Optional.of(new String(c.doFinal(all, IV_BYTES, all.length - IV_BYTES), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            return Optional.empty();
        }
    }

    /** 页面上显示的提示：后 4 位（太短的只显示有没有） */
    public static String hint(String plain) {
        return plain.length() < 12 ? "****" : "****" + plain.substring(plain.length() - 4);
    }
}
