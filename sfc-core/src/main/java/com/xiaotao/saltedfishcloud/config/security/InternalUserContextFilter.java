package com.xiaotao.saltedfishcloud.config.security;

import com.sfc.cloud.auth.SfcInternalAuthConstants;
import com.sfc.cloud.auth.SfcInternalTokenVerificationResult;
import com.sfc.cloud.trust.SfcTrustHeaders;
import com.sfc.common.model.json.SfcJsonResult;
import com.xiaotao.saltedfishcloud.model.po.User;
import com.xiaotao.saltedfishcloud.model.po.UserPrincipal;
import com.xiaotao.saltedfishcloud.service.user.UserService;
import com.xiaotao.saltedfishcloud.utils.SecureUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 内部接口委托用户上下文过滤器。
 *
 * <p>仅当请求已被 {@code SfcInternalAuthFilter} 校验通过（请求属性中存在有效的
 * {@link SfcInternalTokenVerificationResult}）且未携带用户 Token 时，才读取
 * {@link SfcTrustHeaders#UID} 并按该 uid 建立 Spring Security 用户上下文。普通网关请求即使
 * 携带 {@code X-Sfc-Uid} 也不会被本过滤器信任。</p>
 *
 * <p>判定语义：请求头缺失、空串或 {@code "0"} 表示不指定委托用户；正整数按 uid 从用户服务加载
 * 完整 {@link UserPrincipal}（管理员标记以数据库中的用户类型为准）；非法值、用户不存在或与当前
 * 已认证用户不一致时直接返回 403。请求带有用户 Token 但认证未通过（无效/已过期/已注销）时，
 * 以 Token 认证结果为准，不使用 {@code X-Sfc-Uid} 兜底。</p>
 */
@Slf4j
@RequiredArgsConstructor
public class InternalUserContextFilter extends OncePerRequestFilter {

    /** 拒绝响应消息（不暴露内部判定细节） */
    private static final String REJECT_MESSAGE = "无效的用户身份上下文";

    /** 用户服务，用于按 uid 加载完整用户主体 */
    private final UserService userService;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        Object attribute = request.getAttribute(SfcInternalAuthConstants.Attr.TOKEN_VERIFICATION_RESULT);
        if (!(attribute instanceof SfcInternalTokenVerificationResult verification) || !verification.valid()) {
            filterChain.doFilter(request, response);
            return;
        }

        String rawUid = request.getHeader(SfcTrustHeaders.UID);
        if (rawUid == null || rawUid.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }
        String trimmedUid = rawUid.trim();
        if (SfcTrustHeaders.ANONYMOUS_UID.equals(trimmedUid)) {
            filterChain.doFilter(request, response);
            return;
        }

        long uid;
        try {
            uid = Long.parseLong(trimmedUid);
        } catch (NumberFormatException e) {
            reject(response, verification, trimmedUid, "X-Sfc-Uid 不是合法数字");
            return;
        }
        if (uid <= 0) {
            reject(response, verification, trimmedUid, "X-Sfc-Uid 必须为正整数");
            return;
        }

        UserPrincipal authenticated = SecureUtils.getSpringSecurityUser();
        if (authenticated != null) {
            if (authenticated.getId() != null && authenticated.getId() == uid) {
                filterChain.doFilter(request, response);
                return;
            }
            reject(response, verification, trimmedUid, "X-Sfc-Uid 与当前认证用户不一致");
            return;
        }

        if (SecureUtils.getToken(request) != null) {
            // 请求带有用户 Token 但未被 JwtAuthenticationFilter 认证成功（无效/已过期/已注销）：
            // 不能再用 X-Sfc-Uid 建立身份，保持未认证状态。
            log.debug("[内部接口] 用户 Token 未认证通过，忽略 X-Sfc-Uid: issuer={}, jti={}, headerUid={}",
                    verification.issuer(), verification.jti(), trimmedUid);
            filterChain.doFilter(request, response);
            return;
        }

        User user = userService.getUserById(uid);
        UserPrincipal principal = UserPrincipal.from(user);
        if (principal == null) {
            reject(response, verification, trimmedUid, "用户不存在或用户主体加载失败");
            return;
        }

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
        log.debug("[内部接口] 已绑定委托用户上下文: issuer={}, jti={}, uid={}",
                verification.issuer(), verification.jti(), uid);
        filterChain.doFilter(request, response);
    }

    /**
     * 拒绝本次请求并返回统一的 403 JSON 响应。
     *
     * @param response     当前响应
     * @param verification 内部凭证校验结果（仅用于日志定位）
     * @param rawUid       原始用户身份头取值
     * @param reason       拒绝原因
     * @throws IOException 写出响应失败时抛出
     */
    private void reject(HttpServletResponse response,
                        SfcInternalTokenVerificationResult verification,
                        String rawUid,
                        String reason) throws IOException {
        SecurityContextHolder.clearContext();
        log.warn("[内部接口] 拒绝委托用户上下文: issuer={}, jti={}, headerUid={}, reason={}",
                verification.issuer(), verification.jti(), rawUid, reason);
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE + ";charset=utf-8");
        response.getWriter().print(SfcJsonResult.getInstance(403, null, REJECT_MESSAGE));
    }
}
