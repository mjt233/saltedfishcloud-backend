package com.sfc.cloud.remote.client;

import com.sfc.cloud.auth.SfcInternalTokenIssuer;
import com.sfc.cloud.auth.client.SfcInternalTokenFeignInterceptor;
import com.sfc.cloud.auth.client.SfcInternalTokenRequestInitializer;
import com.sfc.cloud.remote.client.support.*;
import com.sfc.cloud.constants.SfcServiceName;
import feign.Client;
import feign.RequestInterceptor;
import feign.codec.ErrorDecoder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;

/**
 * 远程客户端自动装配。
 *
 * <p>两条链路各自要带两类凭证，互不混淆：</p>
 * <ul>
 *   <li><b>服务身份</b>：{@link SfcInternalTokenFeignInterceptor} / {@link SfcInternalTokenRequestInitializer}
 *       ——每次出站请求新签一个内部调用凭证（HS256 JWT），与入站上下文无关；</li>
 *   <li><b>用户凭证</b>：{@link FeignCredentialForwardingInterceptor} / {@link SfcCredentialRequestInitializer}
 *       ——把入站请求的用户凭证透传给 core；没有入站请求上下文时，若存在可选的
 *       {@link SfcBoundUserUidProvider}，则补充当前线程绑定用户的 {@code X-Sfc-Uid}（仅限内部接口信任）。</li>
 * </ul>
 *
 * <p>签发器与校验器由 {@code sfc-auth} SDK 的自动装配提供（配置项前缀 {@code sfc.internal}）。</p>
 */
@AutoConfiguration
@ConditionalOnClass(Client.class)
@EnableFeignClients(clients = {SfcCoreFileFeignClient.class, SfcCoreUserFeignClient.class, SfcCoreConfigFeignClient.class,
        SfcCoreProxyFeignClient.class, SfcCoreAttachStorageFeignClient.class})
@EnableConfigurationProperties(SfcRemoteClientProperties.class)
public class SfcRemoteClientAutoConfiguration {

    /**
     * 凭证透传拦截器（Feign）
     *
     * @param boundUserUidProviderProvider 线程绑定用户 uid 提供者（可选）
     * @return Feign 请求拦截器
     */
    @Bean
    @ConditionalOnMissingBean(name = "sfcCredentialForwardingInterceptor")
    public RequestInterceptor sfcCredentialForwardingInterceptor(
            ObjectProvider<SfcBoundUserUidProvider> boundUserUidProviderProvider) {
        return new FeignCredentialForwardingInterceptor(boundUserUidProviderProvider.getIfAvailable());
    }

    /**
     * 服务间调用凭证拦截器（Feign）：为每次调用签发内部调用凭证。
     * 若未启用服务间内部认证机制，则不注册这个Bean
     *
     * @param issuer 凭证签发器（由 sfc-auth SDK 提供）
     * @return Feign 请求拦截器
     */
    @Bean
    @ConditionalOnMissingBean(name = "sfcInternalTokenInterceptor")
    @ConditionalOnBean(SfcInternalTokenIssuer.class)
    public RequestInterceptor sfcInternalTokenInterceptor(SfcInternalTokenIssuer issuer) {
        return new SfcInternalTokenFeignInterceptor(issuer);
    }

    /** core 错误信封解码器（Feign） */
    @Bean
    @ConditionalOnMissingBean
    public ErrorDecoder sfcRemoteErrorDecoder() {
        return new SfcRemoteErrorDecoder();
    }

    /**
     * sfc-core 网盘文件操作统一客户端（对外唯一调用入口）。
     *
     * @param feignClient        Feign 链路实现：列表 / 搜索 / 创建目录 / 重命名 / 复制 / 移动 / 删除
     * @param properties         客户端配置项
     * @param loadBalancerClient 服务发现选路客户端
     * @param issuer             内部调用凭证签发器
     * @param boundUserUidProviderProvider 线程绑定用户 uid 提供者（可选）
     * @return 统一入口客户端
     */
    @Bean
    @ConditionalOnMissingBean
    public SfcCoreFileClient sfcCoreFileClient(SfcCoreFileFeignClient feignClient,
                                               SfcRemoteClientProperties properties,
                                               LoadBalancerClient loadBalancerClient,
                                               @Autowired(required = false) SfcInternalTokenIssuer issuer,
                                               ObjectProvider<SfcBoundUserUidProvider> boundUserUidProviderProvider
    ) {
        SfcBoundUserUidProvider boundUserUidProvider = boundUserUidProviderProvider.getIfAvailable();
        return new SfcCoreFileClient(feignClient,
                buildStreamFileClient(properties, loadBalancerClient, issuer, boundUserUidProvider),
                boundUserUidProvider);
    }

    /**
     * 构建 sfc-core 附属存储统一远程客户端。
     *
     * @param feignClient                   Feign 链路实现
     * @param properties                    客户端配置项
     * @param loadBalancerClient            服务发现选路客户端
     * @param issuer                        内部调用凭证签发器
     * @param boundUserUidProviderProvider  线程绑定用户 uid 提供者（可选）
     * @return 附属存储统一远程客户端
     */
    @Bean
    @ConditionalOnMissingBean
    public SfcCoreAttachStorageClient sfcCoreAttachStorageClient(
            SfcCoreAttachStorageFeignClient feignClient,
            SfcRemoteClientProperties properties,
            LoadBalancerClient loadBalancerClient,
            @Autowired(required = false) SfcInternalTokenIssuer issuer,
            ObjectProvider<SfcBoundUserUidProvider> boundUserUidProviderProvider) {
        SfcBoundUserUidProvider boundUserUidProvider = boundUserUidProviderProvider.getIfAvailable();
        RestClient restClient = buildCoreStreamRestClient(properties, loadBalancerClient, issuer,
                boundUserUidProvider);
        return new SfcCoreAttachStorageClient(feignClient,
                new SfcCoreStreamAttachStorageClient(restClient), boundUserUidProvider);
    }

    /**
     * sfc-core 用户身份查询统一客户端（获取当前用户与管理员判定）。
     *
     * @param feignClient Feign 链路实现：获取当前登录用户
     * @return 用户身份查询客户端
     */
    @Bean
    @ConditionalOnMissingBean
    public SfcCoreUserClient sfcCoreUserClient(SfcCoreUserFeignClient feignClient) {
        return new SfcCoreUserClient(feignClient);
    }

    /**
     * sfc-core 代理节点查询统一客户端（按用户查询可用代理）。
     *
     * @param feignClient Feign 链路实现：按用户查询可用代理
     * @return 代理节点查询客户端
     */
    @Bean
    @ConditionalOnMissingBean
    public SfcCoreProxyClient sfcCoreProxyClient(SfcCoreProxyFeignClient feignClient) {
        return new SfcCoreProxyClient(feignClient);
    }

    /**
     * 构建流式上传客户端（包内实现，不注册为 bean）。
     *
     * @param properties         客户端配置项
     * @param loadBalancerClient 服务发现选路客户端
     * @param issuer             内部调用凭证签发器
     * @param boundUserUidProvider 线程绑定用户 uid 提供者（可选）
     * @return 流式上传客户端
     */
    private SfcCoreStreamFileClient buildStreamFileClient(SfcRemoteClientProperties properties,
                                                          LoadBalancerClient loadBalancerClient,
                                                          SfcInternalTokenIssuer issuer,
                                                          SfcBoundUserUidProvider boundUserUidProvider) {
        return new SfcCoreStreamFileClient(
                buildCoreStreamRestClient(properties, loadBalancerClient, issuer, boundUserUidProvider));
    }

    /**
     * 构建可透传服务身份和用户凭证的 core 流式 RestClient。
     *
     * @param properties            客户端配置项
     * @param loadBalancerClient    服务发现选路客户端
     * @param issuer                内部调用凭证签发器
     * @param boundUserUidProvider  线程绑定用户 uid 提供者
     * @return 已配置的 RestClient
     */
    private RestClient buildCoreStreamRestClient(SfcRemoteClientProperties properties,
                                                 LoadBalancerClient loadBalancerClient,
                                                 SfcInternalTokenIssuer issuer,
                                                 SfcBoundUserUidProvider boundUserUidProvider) {
        HttpClient.Builder httpClientBuilder = HttpClient.newBuilder();
        if (properties.getConnectTimeout() != null) {
            httpClientBuilder.connectTimeout(properties.getConnectTimeout());
        }
        JdkClientHttpRequestFactory jdkRequestFactory = new JdkClientHttpRequestFactory(httpClientBuilder.build());
        if (properties.getReadTimeout() != null) {
            jdkRequestFactory.setReadTimeout(properties.getReadTimeout());
        }
        ClientHttpRequestFactory requestFactory = new SfcLoadBalancedClientHttpRequestFactory(
                jdkRequestFactory, loadBalancerClient);
        RestClient restClient = RestClient.builder()
                .baseUrl("lb://" + SfcServiceName.CORE)
                .requestFactory(requestFactory)
                // 服务身份（每请求签发内部调用凭证，与入站上下文无关）＋ 用户凭证透传（有入站上下文时）
                .requestInitializers(initializers -> {
                    initializers.add(new SfcInternalTokenRequestInitializer(issuer));
                    initializers.add(new SfcCredentialRequestInitializer(boundUserUidProvider));
                })
                .defaultStatusHandler(new SfcRemoteResponseErrorHandler())
                .build();
        return restClient;
    }
}
