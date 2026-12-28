package com.xiaotao.saltedfishcloud.config.oidc;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * OIDC 服务端配置属性。
 * 绑定配置前缀 {@code sys.oidc}，用于控制内置 OIDC/OAuth2 授权服务器的行为。
 */
@Data
@ConfigurationProperties(prefix = "sys.oidc")
public class OidcServerProperty {

    /**
     * 验证配置的合法性。
     * <p>
     * 当 {@code enabled=false} 时，跳过所有校验。
     * </p>
     */
    public void validate() {
    }

    /**
     * 是否启用内置 OIDC 授权服务器，默认 {@code false}。
     */
    private boolean enabled = false;

    /**
     * OAuth2 授权端点路径，默认 {@code /oauth2/authorize}。
     */
    private String authorizationEndpoint = "/oauth2/authorize";

    /**
     * OAuth2 令牌端点路径，默认 {@code /oauth2/token}。
     */
    private String tokenEndpoint = "/oauth2/token";

    /**
     * OAuth2 设备授权端点路径，默认 {@code /oauth2/device_authorization}。
     */
    private String deviceAuthorizationEndpoint = "/oauth2/device_authorization";

    /**
     * OAuth2 设备核验端点路径，默认 {@code /oauth2/device_verification}。
     */
    private String deviceVerificationEndpoint = "/oauth2/device_verification";

    /**
     * OIDC 用户信息端点路径，默认 {@code /oauth2/userinfo}。
     */
    private String userInfoEndpoint = "/oauth2/userinfo";

    /**
     * JWK Set 端点路径，默认 {@code /oauth2/jwks}。
     */
    private String jwkSetEndpoint = "/oauth2/jwks";

    /**
     * 令牌吊销端点路径，默认 {@code /oauth2/revoke}。
     */
    private String revocationEndpoint = "/oauth2/revoke";

    /**
     * 令牌内省端点路径，默认 {@code /oauth2/introspect}。
     */
    private String introspectionEndpoint = "/oauth2/introspect";

    /**
     * OIDC 退出端点路径，默认 {@code /connect/logout}。
     */
    private String logoutEndpoint = "/connect/logout";

    /**
     * OAuth2 授权确认页面路径，默认 {@code /oauth}。
     */
    private String consentPage = "/oauth";

    /**
     * 设备授权确认页面路径，默认 {@code /oauth?grant_type=user_code}。
     */
    private String deviceConsentPage = "/oauth?grant_type=user_code";

    /**
     * 设备授权成功后重定向地址，默认 {@code /oauth?grant_type=user_code&success=true}。
     */
    private String deviceVerificationSuccessUri = "/oauth?grant_type=user_code&success=true";

    /**
     * 设备授权失败后重定向地址，默认 {@code /oauth?grant_type=user_code&error=invalid_user_code}。
     */
    private String deviceVerificationErrorUri = "/oauth?grant_type=user_code&error=invalid_user_code";

    /**
     * 访问令牌（access_token）有效期，默认 5 分钟。
     */
    private Duration accessTokenTimeToLive = Duration.ofMinutes(5);

    /**
     * 刷新令牌（refresh_token）有效期，默认 30 天。
     * <p>开启刷新令牌轮换时，每次刷新都会签发新令牌并重新计算过期时间，从而形成滑动会话。</p>
     */
    private Duration refreshTokenTimeToLive = Duration.ofDays(30);

    /**
     * 是否复用刷新令牌，默认 {@code false}（开启刷新令牌轮换）。
     * <p>关闭复用时，每次刷新都会签发新的 refresh_token 并使旧令牌失效。</p>
     */
    private boolean reuseRefreshTokens = false;

}
