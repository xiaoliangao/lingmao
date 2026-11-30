package com.lingmao.scm.common.secret;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 存进库里的密钥（RFC 022 §2）：加密能解回来、每次密文不一样、换了 JWT_SECRET 解不开 */
class SecretBoxTest {

    /** 规则：同一把钥匙解得开；密文里看不到明文；同一个密钥两次加密不一样（IV 随机） */
    @Test
    void sealAndOpen() {
        SecretBox box = new SecretBox("root-secret-for-test-0123456789");
        String a = box.seal("sk-abcdef123456");
        String b = box.seal("sk-abcdef123456");
        assertThat(a).startsWith("v1:").doesNotContain("abcdef").isNotEqualTo(b);
        assertThat(box.open(a)).contains("sk-abcdef123456");
        assertThat(box.open(b)).contains("sk-abcdef123456");
    }

    /** 规则：换了 JWT_SECRET（迁到新服务器）、密文被改过、格式不对：解不开，返回空，不报错 */
    @Test
    void wrongKeyOrTampered_isEmpty() {
        String sealed = new SecretBox("root-secret-for-test-0123456789").seal("sk-abcdef123456");
        assertThat(new SecretBox("another-root-secret-9876543210").open(sealed)).isEmpty();
        SecretBox box = new SecretBox("root-secret-for-test-0123456789");
        String tampered = sealed.substring(0, sealed.length() - 4) + (sealed.endsWith("AAAA") ? "BBBB" : "AAAA");
        assertThat(box.open(tampered)).isEmpty();
        assertThat(box.open("plain-text")).isEmpty();
        assertThat(box.open("v1:%%%")).isEmpty();
        assertThat(SecretBox.hint("sk-abcdef123456")).isEqualTo("****3456");
        assertThat(SecretBox.hint("short")).isEqualTo("****");
    }
}
