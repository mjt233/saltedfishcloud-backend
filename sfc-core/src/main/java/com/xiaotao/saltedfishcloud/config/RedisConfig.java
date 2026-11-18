package com.xiaotao.saltedfishcloud.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.data.redis.stream.StreamMessageListenerContainer;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.type.TypeFactory;

import java.time.Duration;
import java.util.concurrent.Executors;

/**
 * Redis 配置类，负责配置 RedisTemplate、消息监听容器等。
 * 当 sys.redis.enabled=true（默认值）时启用。
 */
@Configuration
@ConditionalOnProperty(prefix = "sys.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
@Slf4j
public class RedisConfig {
    private final RedisConnectionFactory factory;

    /**
     * 构造 Redis 配置。
     *
     * @param factory Redis 连接工厂
     */
    @Autowired
    public RedisConfig(RedisConnectionFactory factory) {
        this.factory = factory;
    }

    /**
     * 创建 Redis Stream 消息监听容器。
     * 用于处理 Redis Stream 中的消息（如异步任务的消息队列）。
     *
     * @return Redis Stream 消息监听���器，用于接收和处理 Redis Stream 消息
     */
    @Bean
    public StreamMessageListenerContainer<String, MapRecord<String, String, String>> stringRecordStreamMessageListenerContainer() {;
        StreamMessageListenerContainer<String, MapRecord<String, String, String>> container = StreamMessageListenerContainer.create(factory, StreamMessageListenerContainer.StreamMessageListenerContainerOptions.builder()
                .batchSize(10)
                .errorHandler(t -> log.error("[消息队列]监听出现错误: ", t))
                .pollTimeout(Duration.ofSeconds(10))
                .executor(Executors.newCachedThreadPool())
                .build());
        container.start();
        return container;
    }

    /**
     * 创建并配置 RedisTemplate Bean。
     * 用于与 Redis 交互，提供一致的序列化/反序列化策略。
     *
     * @return RedisTemplate 实例，支持对象序列化
     */
    @Bean
    public RedisTemplate<String, Object> redisTemplate() {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        StringRedisSerializer stringRedisSerializer = new StringRedisSerializer();
        template.setKeySerializer(stringRedisSerializer);
        template.setValueSerializer(createValueSerializer());
        template.setHashKeySerializer(stringRedisSerializer);
        template.setHashValueSerializer(stringRedisSerializer);
        template.setConnectionFactory(factory);
        return template;
    }

    /**
     * 创建 Redis 值序列化器。
     * <p>使用 Jackson 3 的通用 JSON 序列化器并开启默认类型信息（{@code @class} 属性），
     * 使 Redis 中缓存的对象能够还原为原始类型；日期按时间戳写出，与历史序列化结果保持一致。</p>
     *
     * @return Redis 值序列化器
     */
    private GenericJacksonJsonRedisSerializer createValueSerializer() {
        TypeFactory typeFactory = TypeFactory.createDefaultInstance()
                .withClassLoader(Thread.currentThread().getContextClassLoader());
        return GenericJacksonJsonRedisSerializer.builder()
                .enableUnsafeDefaultTyping()
                .typePropertyName("@class")
                .customize(builder -> builder
                        .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS)
                        .enable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
                        .typeFactory(typeFactory))
                .build();
    }

    /**
     * 创建 Redis 发布/订阅消息监听容器。
     * 用于监听 Redis 发布/订阅消息（如 RPC 调用、事件通知等）。
     *
     * @param factory Redis 连接工厂
     * @return Redis 消息监听容器
     */
    @Bean
    public RedisMessageListenerContainer redisMessageListenerContainer(RedisConnectionFactory factory) {
        final RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(factory);
        return container;
    }
}
