package com.sfc.cloud.remote.client.support;

import com.sfc.cloud.constants.SfcRemoteConstants;
import com.sfc.cloud.remote.client.SfcBoundUserUidProvider;
import com.sfc.cloud.trust.SfcTrustHeaders;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestInitializer;

/**
 * RestClient 凭证透传初始化器。语义与 Feign 的 {@link FeignCredentialForwardingInterceptor} 一致：
 * 把入站请求的凭证（Token 头 / 查询参数 / token Cookie）与网关注入的 {@code X-Sfc-Uid} 原样带到回调请求上，
 * 不产生、不解析、不校验任何凭证；无 HTTP 上下文时只在提供线程绑定用户 uid 的情况下补充 {@code X-Sfc-Uid}。
 *
 * <p>这里刻意<b>不</b>使用 {@link org.springframework.http.client.ClientHttpRequestInterceptor}：
 * {@code DefaultRestClient} 只要装配了拦截器，就会改用 {@code InterceptingClientHttpRequestFactory}，
 * 其请求继承 {@code AbstractBufferingClientHttpRequest}，会把整个请求体缓冲进内存（276MB 文件上传直接 OOM）。
 * 初始化器在请求写出之前执行，不影响流式写出。</p>
 *
 * <p>没有入站 HTTP 请求上下文时，如果提供了 {@link SfcBoundUserUidProvider}，则用当前线程绑定的
 * 用户 uid 补充 {@code X-Sfc-Uid}（仅在该请求尚未携带此头时）。</p>
 */
@Slf4j
public class SfcCredentialRequestInitializer implements ClientHttpRequestInitializer {

    /** 无入站请求上下文时用于补充 uid 的回退提供者；可为 null */
    private final @Nullable SfcBoundUserUidProvider boundUserUidProvider;

    /**
     * 构造初始化器。
     *
     * @param boundUserUidProvider 无入站请求上下文时用于补充 uid 的提供者；可为 null
     */
    public SfcCredentialRequestInitializer(@Nullable SfcBoundUserUidProvider boundUserUidProvider) {
        this.boundUserUidProvider = boundUserUidProvider;
    }

    @Override
    public void initialize(@NonNull ClientHttpRequest request) {
        HttpServletRequest inbound = SfcCredentialResolver.currentRequest();
        if (inbound != null) {
            forwardToken(inbound, request);
            forwardUid(inbound, request);
            return;
        }
        forwardBoundUid(request);
    }

    /**
     * 透传用户凭证。
     *
     * @param inbound 入站请求
     * @param request 出站请求
     */
    private void forwardToken(HttpServletRequest inbound, ClientHttpRequest request) {
        if (request.getHeaders().containsHeader(SfcRemoteConstants.HEADER_TOKEN)) {
            return;
        }
        String token = SfcCredentialResolver.resolveToken(inbound);
        if (token == null) {
            return;
        }
        // 凭证是敏感数据：不记录其值
        request.getHeaders().set(SfcRemoteConstants.HEADER_TOKEN, token);
        log.debug("[sfc-remote] 已透传入站凭证");
    }

    /**
     * 透传用户身份头。
     *
     * @param inbound 入站请求
     * @param request 出站请求
     */
    private void forwardUid(HttpServletRequest inbound, ClientHttpRequest request) {
        if (request.getHeaders().containsHeader(SfcTrustHeaders.UID)) {
            return;
        }
        String uid = SfcCredentialResolver.resolveUid(inbound);
        if (uid != null) {
            request.getHeaders().set(SfcTrustHeaders.UID, uid);
        }
    }

    /**
     * 无入站 HTTP 请求上下文时，按线程绑定的用户 uid 补充身份头。
     *
     * @param request 出站请求
     */
    private void forwardBoundUid(ClientHttpRequest request) {
        if (boundUserUidProvider == null || request.getHeaders().containsHeader(SfcTrustHeaders.UID)) {
            return;
        }
        Long uid = boundUserUidProvider.getBoundUid();
        if (uid != null && uid > 0) {
            request.getHeaders().set(SfcTrustHeaders.UID, String.valueOf(uid));
            log.debug("[sfc-remote] 已从线程绑定用户补充 uid 身份头");
        }
    }
}
