package com.sfc.ext.localmq.config;

import com.sfc.ext.localmq.core.LocalBroadcastService;
import com.sfc.ext.localmq.core.LocalMQService;
import com.xiaotao.saltedfishcloud.service.message.broadcast.BroadcastService;
import com.xiaotao.saltedfishcloud.service.message.mq.MQService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 本地 {@link MQService} 与 {@link BroadcastService} 插件自动配置。
 * <p>
 * 当 {@code sys.service.mq-provider=local} 时提供本地内存消息队列实现；
 * 当 {@code sys.service.broadcast-provider=local} 时提供本地内存广播实现。
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(LocalMQProperties.class)
public class LocalMQAutoConfiguration {

    /**
     * 注册本地 MQ 实现。
     *
     * @param properties 本地 MQ 配置属性
     * @return 本地 MQ 服务实现，容器关闭时会显式停止本地消费线程
     */
    @Bean(destroyMethod = "shutdown")
    @ConditionalOnProperty(prefix = "sys.service", name = "mq-provider", havingValue = "local")
    public MQService localMqService(LocalMQProperties properties) {
        log.info("=========== 正在使用本地基于内存的 MQ 实现，适用于单实例部署 ===========");
        log.info("本地 MQ 队列最大长度: {}", properties.getMaxQueueSize() > 0 ? properties.getMaxQueueSize() : "不限制");
        return new LocalMQService(properties);
    }

    /**
     * 注册本地广播实现。
     *
     * @return 本地广播服务实现，容器关闭时会清理广播订阅
     */
    @Bean(destroyMethod = "shutdown")
    @ConditionalOnProperty(prefix = "sys.service", name = "broadcast-provider", havingValue = "local")
    public BroadcastService localBroadcastService() {
        log.info("=========== 正在使用本地基于内存的广播实现，适用于单实例部署 ===========");
        return new LocalBroadcastService();
    }
}
