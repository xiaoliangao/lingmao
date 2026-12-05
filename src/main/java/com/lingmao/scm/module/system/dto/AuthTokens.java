package com.lingmao.scm.module.system.dto;

/**
 * 只在服务端内部传；JSON 里只返回 accessToken。
 * @param accessToken 访问令牌
 * @param refreshToken 刷新凭据，仅写入 HttpOnly Cookie
 * @param browserToken 浏览器绑定凭据，仅写入 HttpOnly Cookie
 * @param maxAgeSeconds Cookie 剩余秒数；null 表示会话 Cookie，不设置 Max-Age / Expires
 */
public record AuthTokens(String accessToken, String refreshToken, String browserToken, Long maxAgeSeconds) {
    /** 按秒指定持久 Cookie 的有效期。 */
    public AuthTokens(String accessToken, String refreshToken, String browserToken, long maxAgeSeconds) {
        this(accessToken, refreshToken, browserToken, Long.valueOf(maxAgeSeconds));
    }
}
