package com.sfc.cloud.trust;

import lombok.experimental.UtilityClass;

/**
 * 网关与微服务之间的「信任头」契约常量。
 */
@UtilityClass
public class SfcTrustHeaders {

    /**
     * 当前用户 uid 的请求头名。
     *
     * <p>外部请求由网关注入：凭证有效时为验签得到的用户 id，否则为 {@link #ANONYMOUS_UID}。
     * 服务间调用也可在已通过内部调用凭证校验的 {@code /api/internal/**} 请求中携带该头，
     * 表示使用指定用户的身份上下文；服务端只有在内部凭证校验通过后才可信任。</p>
     *
     * 以下情况可完全信任该请求头：
     * <ul>
     *     <li>来自网关的请求</li>
     *     <li>服务间内部调用（一般为/api/internal下的接口），且存在已验证的 X-Sfc-Internal-Token </li>
     * </ul>
     */
    public static final String UID = "X-Sfc-Uid";

    /** 标识请求来自网关的请求头名，取值为 {@link #GATEWAY_NAME} */
    public static final String FROM_GATEWAY = "X-From-Gateway";

    /** {@link #FROM_GATEWAY} 的固定取值 */
    public static final String GATEWAY_NAME = "sfc-gateway";

    /** 无凭证 / 凭证无效时的 uid 取值，与公共资源 uid=0 的约定一致 */
    public static final String ANONYMOUS_UID = "0";
}
