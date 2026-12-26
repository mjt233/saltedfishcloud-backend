package com.xiaotao.saltedfishcloud.config.security;

import com.xiaotao.saltedfishcloud.annotations.AllowAnonymous;
import com.xiaotao.saltedfishcloud.dao.redis.TokenService;
import com.xiaotao.saltedfishcloud.helper.Md5PasswordEncoder;
import com.sfc.common.model.json.SfcJsonResult;
import com.xiaotao.saltedfishcloud.service.log.LogRecordManager;
import com.xiaotao.saltedfishcloud.service.user.UserService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.*;

/**
 * SpringSecurity配置类
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity(jsr250Enabled = true)
public class SecurityConfig {

    private static final String LOGIN_URI = "/api/user/token";

    @Bean
    public PasswordEncoder md5PasswordEncoder() {
        return new Md5PasswordEncoder();
    }

    @Bean
    public DaoAuthenticationProvider daoAuthenticationProvider(
            UserDetailsService userDetailsService,
            PasswordEncoder md5PasswordEncoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(md5PasswordEncoder);
        return provider;
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration authenticationConfiguration) throws Exception {
        return authenticationConfiguration.getAuthenticationManager();
    }

    @Bean
    @Order(2)
    public SecurityFilterChain filterChain(HttpSecurity http,
                                           AuthenticationManager authenticationManager,
                                           UserService userService,
                                           LogRecordManager logRecordManager,
                                           UserDetailsService userDetailsService,
                                           TokenService tokenService,
                                           JwtAuthenticationFilter jwtAuthenticationFilter,
                                           RequestMappingHandlerMapping requestMappingHandlerMapping
    ) throws Exception {
        http.cors(httpSecurityCorsConfigurer -> httpSecurityCorsConfigurer.configurationSource(corsConfigurationSource()));
        http.sessionManagement(httpSecuritySessionManagementConfigurer -> httpSecuritySessionManagementConfigurer.sessionCreationPolicy(SessionCreationPolicy.STATELESS));


        //  添加Jwt登录和验证过滤器
        JwtLoginFilter loginFilter = new JwtLoginFilter(LOGIN_URI, authenticationManager, tokenService, logRecordManager, userService);
        http.addFilterBefore(loginFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .csrf(AbstractHttpConfigurer::disable);
        // 已通过内部凭证校验且携带 X-Sfc-Uid 的内部调用，在 JWT 认证之后按该用户建立身份上下文
        http.addFilterAfter(new InternalUserContextFilter(userService), JwtAuthenticationFilter.class);

        //  处理过滤器链中出现的异常
        http.exceptionHandling(httpSecurityExceptionHandlingConfigurer -> httpSecurityExceptionHandlingConfigurer
                .authenticationEntryPoint((request, response, authException) -> {
                    response.setContentType("application/json;charset=utf-8");
                    response.setStatus(403);
                    response.getWriter().print(SfcJsonResult.getInstance(403, null, "拒绝访问，权限不足或登录已过期/无效"));
                })
        );

        //  放行公共API和登录API
        http.authorizeHttpRequests(authorize -> authorize
                .requestMatchers(
                        "/","/static-extension.json", "/api/oauth/callback/**","/ext/**",
                        "/assets/**", "/oauth/assets/**", "/oauth/index.html", "/oauth", "/oauth/",
                        "/static/**", "/api/static/**", "/favicon.ico", "/index.*",
                        // 容器错误页转发路径：错误分发（如 multipart 超限触发的 413）不属于业务接口鉴权范围。
                        // 若不放行，错误页请求会再次被认证入口点拦截，把真实的 413/500 伪装成 403“拒绝访问”，
                        // 既误导调用方，也让服务端日志更难定位问题（见 SecurityConfig#filterChain）
                        "/error"
                )
                .permitAll()
                .requestMatchers(getAnonymousUrls(requestMappingHandlerMapping)).permitAll()
                .requestMatchers(HttpMethod.POST, LOGIN_URI).permitAll()
                .anyRequest()
                .authenticated()
        );

        http.userDetailsService(userDetailsService);
        return http.build();
    }


    private CorsConfigurationSource corsConfigurationSource() {
        final CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOriginPatterns(Collections.singletonList("*"));
        configuration.setAllowedMethods(Arrays.asList("HEAD", "GET", "POST", "PUT", "DELETE", "PATCH"));configuration.setAllowCredentials(true);
        configuration.setAllowedHeaders(Arrays.asList("Authorization", "Cache-Control", "X-User-Agent", "Content-Type", "Token",
                com.sfc.cloud.local.registry.SfcLocalRegistryConstants.PASSWORD_HEADER));
        final UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    /**
     * 获取已注册的控制器路由中允许匿名访问的URL
     * @return 允许匿名访问的URL
     */
    public String[] getAnonymousUrls(RequestMappingHandlerMapping requestMappingHandlerMapping) {
        Map<RequestMappingInfo, HandlerMethod> handlerMethods = requestMappingHandlerMapping.getHandlerMethods();
        Set<String> res = new HashSet<>();
        handlerMethods.forEach((info, method) -> {
            AllowAnonymous an = method.getMethod().getAnnotation(AllowAnonymous.class);
            if (an != null) {
                res.addAll(info.getPatternValues());
            }
        });
        return res.toArray(new String[0]);
    }
}
