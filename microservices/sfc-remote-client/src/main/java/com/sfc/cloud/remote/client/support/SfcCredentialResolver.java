package com.sfc.cloud.remote.client.support;

import com.sfc.cloud.constants.SfcRemoteConstants;
import com.sfc.cloud.remote.client.SfcBoundUserUidProvider;
import com.sfc.cloud.remote.client.model.InternalApiCredentials;
import com.sfc.cloud.trust.SfcTrustHeaders;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 入站凭证解析工具。Feign 拦截器、RestClient 初始化器与下载身份捕获共用同一套解析规则，
 * 避免多处实现产生语义漂移。
 */
public final class SfcCredentialResolver {

    /** 工具类不允许实例化 */
    private SfcCredentialResolver() {
    }

    /**
     * 捕获当前调用身份，供延迟下载在后续每次请求时显式复用。
     *
     * <p>有入站请求时捕获其 Token 与 {@code X-Sfc-Uid}；无入站请求时不捕获 Token，
     * 并按现有规则捕获线程绑定 uid。</p>
     *
     * @param boundUserUidProvider 无入站请求上下文时用于补充 uid 的提供者；可为 null
     * @return 当前调用身份快照
     */
    public static InternalApiCredentials capture(@Nullable SfcBoundUserUidProvider boundUserUidProvider) {
        HttpServletRequest request = currentRequest();
        if (request != null) {
            return new InternalApiCredentials(resolveToken(request), resolveUid(request));
        }
        Long boundUid = boundUserUidProvider == null ? null : boundUserUidProvider.getBoundUid();
        String uid = boundUid != null && boundUid > 0 ? String.valueOf(boundUid) : null;
        return new InternalApiCredentials(null, uid);
    }

    /**
     * 获取当前线程绑定的入站请求。
     *
     * @return 当前请求；无 HTTP 上下文（如定时任务、消息消费线程）时返回 null
     */
    static HttpServletRequest currentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return servletAttributes.getRequest();
        }
        return null;
    }

    /**
     * 解析入站凭证：请求头 → 查询参数（multipart 请求不读，避免提前消费请求体）→ token Cookie。
     *
     * @param request 入站请求
     * @return 凭证原文；不存在时返回 null
     */
    static String resolveToken(HttpServletRequest request) {
        String token = request.getHeader(SfcRemoteConstants.HEADER_TOKEN);
        if (token == null && !isMultipart(request)) {
            token = request.getParameter(SfcRemoteConstants.PARAM_TOKEN);
        }
        if (token == null) {
            Cookie[] cookies = request.getCookies();
            if (cookies != null) {
                for (Cookie cookie : cookies) {
                    if (SfcRemoteConstants.COOKIE_TOKEN.equals(cookie.getName())) {
                        token = cookie.getValue();
                    }
                }
            }
        }
        return (token == null || token.isBlank()) ? null : token;
    }

    /**
     * 解析网关注入的用户身份头。
     *
     * @param request 入站请求
     * @return uid 原文；不存在时返回 null
     */
    static String resolveUid(HttpServletRequest request) {
        String uid = request.getHeader(SfcTrustHeaders.UID);
        return (uid == null || uid.isBlank()) ? null : uid;
    }

    /**
     * 判断是否为 multipart 请求。
     *
     * @param request 入站请求
     * @return multipart 请求返回 true
     */
    static boolean isMultipart(HttpServletRequest request) {
        String contentType = request.getContentType();
        return contentType != null && contentType.toLowerCase().startsWith("multipart/");
    }
}
