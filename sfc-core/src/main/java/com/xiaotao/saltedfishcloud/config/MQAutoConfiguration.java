package com.xiaotao.saltedfishcloud.config;

import com.xiaotao.saltedfishcloud.service.RedisBroadcastService;
import com.xiaotao.saltedfishcloud.service.RedisMQService;
import com.xiaotao.saltedfishcloud.service.message.broadcast.BroadcastService;
import com.xiaotao.saltedfishcloud.service.message.mq.MQService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.stream.StreamMessageListenerContainer;

/**
 * {@link MQService} 与 {@link BroadcastService} Provider 自动配置。
 * <p>
 * 提供核心模块内置的 Redis {@link MQService} 与 Redis {@link BroadcastService} 自动配置。
 * <p>
 * 本地实现已迁移到 {@code sfc-ext-local-mq} 插件，由插件负责在
 * {@code sys.service.mq-provider=local} / {@code sys.service.broadcast-provider=local} 时提供对应 Bean。
 */
@Slf4j
@Configuration
public class MQAutoConfiguration {

    /**
     * 注册 Redis MQ 实现。
     *
     * @param redisTemplate RedisTemplate
     * @param stringStreamMessageListenerContainer Redis Stream 监听容器
     * @return Redis MQ 服务实现
     */
    @Bean
    @ConditionalOnProperty(prefix = "sys.service", name = "mq-provider", havingValue = "redis", matchIfMissing = true)
    public MQService redisMqService(
            RedisTemplate<String, Object> redisTemplate,
            StreamMessageListenerContainer<String, MapRecord<String, String, String>> stringStreamMessageListenerContainer
    ) {
        log.info("MQService provider: redis");
        return new RedisMQService(redisTemplate, stringStreamMessageListenerContainer);
    }

    /**
     * 注册 Redis 广播消息实现。
     *
     * @param redisTemplate RedisTemplate
     * @param redisMessageListenerContainer Redis 消息监听容器
     * @return Redis 广播消息服务实现
     */
    @Bean
    @ConditionalOnProperty(prefix = "sys.service", name = "broadcast-provider", havingValue = "redis", matchIfMissing = true)
    public BroadcastService redisBroadcastService(
            RedisTemplate<String, Object> redisTemplate,
            RedisMessageListenerContainer redisMessageListenerContainer
    ) {
        log.info("BroadcastService provider: redis");
        return new RedisBroadcastService(redisTemplate, redisMessageListenerContainer);
    }
}
