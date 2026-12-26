package com.sfc.cloud.remote.client.support;

import com.sfc.cloud.constants.SfcRemoteConstants;
import com.sfc.cloud.remote.client.SfcBoundUserUidProvider;
import com.sfc.cloud.trust.SfcTrustHeaders;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;

/**
 * 凭证透传拦截器（Feign）。
 *
 * <p>有入站 HTTP 请求上下文时，原样透传其中的用户凭证与 {@code X-Sfc-Uid}；
 * 没有入站请求上下文时，如果提供了 {@link SfcBoundUserUidProvider}，则将当前线程绑定的用户 uid
 * 写入 {@code X-Sfc-Uid}（仅在该请求尚未携带此头时）。</p>
 */
@Slf4j
public class FeignCredentialForwardingInterceptor implements RequestInterceptor {

    /** 无入站请求上下文时用于补充 uid 的回退提供者；可为 null */
    private final @Nullable SfcBoundUserUidProvider boundUserUidProvider;

    /**
     * 构造拦截器。
     *
     * @param boundUserUidProvider 无入站请求上下文时用于补充 uid 的提供者；可为 null
     */
    public FeignCredentialForwardingInterceptor(@Nullable SfcBoundUserUidProvider boundUserUidProvider) {
        this.boundUserUidProvider = boundUserUidProvider;
    }

    @Override
    public void apply(RequestTemplate template) {
        HttpServletRequest request = SfcCredentialResolver.currentRequest();
        if (request != null) {
            forwardToken(request, template);
            forwardUid(request, template);
            return;
        }
        forwardBoundUid(template);
    }

    /** 透传用户凭证 */
    private void forwardToken(HttpServletRequest request, RequestTemplate template) {
        if (hasHeader(template, SfcRemoteConstants.HEADER_TOKEN)) {
            return;
        }
        String token = SfcCredentialResolver.resolveToken(request);
        if (token == null) {
            return;
        }
        // 凭证是敏感数据：不记录其值
        template.header(SfcRemoteConstants.HEADER_TOKEN, token);
        log.debug("[sfc-remote] 已透传入站凭证");
    }

    /** 透传用户身份头 */
    private void forwardUid(HttpServletRequest request, RequestTemplate template) {
        if (hasHeader(template, SfcTrustHeaders.UID)) {
            return;
        }
        String uid = SfcCredentialResolver.resolveUid(request);
        if (uid != null) {
            template.header(SfcTrustHeaders.UID, uid);
        }
    }

    /**
     * 无入站 HTTP 请求上下文时，按线程绑定的用户 uid 补充身份头。
     *
     * @param template 出站请求模板
     */
    private void forwardBoundUid(RequestTemplate template) {
        if (boundUserUidProvider == null || hasHeader(template, SfcTrustHeaders.UID)) {
            return;
        }
        Long uid = boundUserUidProvider.getBoundUid();
        if (uid != null && uid > 0) {
            template.header(SfcTrustHeaders.UID, String.valueOf(uid));
            log.debug("[sfc-remote] 已从线程绑定用户补充 uid 身份头");
        }
    }

    /** 请求模板是否已包含指定请求头 */
    private boolean hasHeader(RequestTemplate template, String name) {
        return template.headers().keySet().stream().anyMatch(key -> key.equalsIgnoreCase(name));
    }
}
