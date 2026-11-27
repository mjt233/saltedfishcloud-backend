package com.sfc.ext.rocketmq.config;

import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcStringUtils;
import com.sfc.ext.rocketmq.core.RocketMQService;
import com.xiaotao.saltedfishcloud.service.message.broadcast.BroadcastService;
import com.xiaotao.saltedfishcloud.service.message.mq.MQService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RocketMQ {@link MQService} 与 {@link BroadcastService} 插件自动配置。
 * <p>
 * 当 {@code sys.service.mq-provider=rocketmq} 时提供 RocketMQ 消息队列实现；
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(RocketMQProperties.class)
public class RocketMQAutoConfiguration {

    /**
     * 注册 RocketMQ 消息队列服务。
     *
     * @param properties RocketMQ 配置属性
     * @return RocketMQ 消息队列服务实现
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "sys.service", name = "mq-provider", havingValue = "rocketmq")
    public MQService rocketMQService(RocketMQProperties properties) {
        if (!SfcStringUtils.hasText(properties.getNameServer())) {
            throw new SfcJsonException(500, "使用 RocketMQ 作为消息队列时必须配置 sys.service.rocketmq.name-server");
        }
        if (properties.getConsumeThreadMin() <= 0) {
            throw new SfcJsonException(500, "sys.service.rocketmq.consume-thread-min 必须大于 0");
        }
        if (properties.getSendTimeout() <= 0) {
            throw new SfcJsonException(500, "sys.service.rocketmq.send-timeout 必须大于 0");
        }
        boolean hasAccessKey = SfcStringUtils.hasText(properties.getAccessKey());
        boolean hasSecretKey = SfcStringUtils.hasText(properties.getSecretKey());
        if (hasAccessKey != hasSecretKey) {
            throw new SfcJsonException(500, "sys.service.rocketmq.access-key 与 secret-key 必须同时配置");
        }
        log.info("=========== 正在使用 RocketMQ 消息队列实现 ===========");
        log.info("RocketMQ NameServer: {}", properties.getNameServer());
        return new RocketMQService(properties);
    }

    /**
     * 注册 RocketMQ 广播服务。
     *
     * @return RocketMQ 广播服务实现
     */
    @Bean
    @ConditionalOnProperty(prefix = "sys.service", name = "broadcast-provider", havingValue = "rocketmq")
    public BroadcastService rocketMQBroadcastService() {
        throw new UnsupportedOperationException("unsupported broadcast-provider: rocketmq ");
    }
}
