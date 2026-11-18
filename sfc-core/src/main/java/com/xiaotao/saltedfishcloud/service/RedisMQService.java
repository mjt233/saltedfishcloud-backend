package com.xiaotao.saltedfishcloud.service;


import com.fasterxml.jackson.core.JsonProcessingException;
import com.xiaotao.saltedfishcloud.constant.MQTopicConstants;
import com.xiaotao.saltedfishcloud.enums.MQOffsetStrategy;
import com.xiaotao.saltedfishcloud.model.MQMessage;
import com.xiaotao.saltedfishcloud.model.vo.MQMessageRecord;
import com.xiaotao.saltedfishcloud.service.mq.MQService;
import com.xiaotao.saltedfishcloud.service.mq.MQTopic;
import com.sfc.common.utils.SfcClassUtils;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcTypeUtils;
import com.sfc.cloud.data.id.SfcIdUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.Nullable;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.stream.StreamMessageListenerContainer;
import org.springframework.data.redis.stream.Subscription;
import reactor.util.function.Tuple3;
import reactor.util.function.Tuples;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

@Slf4j
@RequiredArgsConstructor
public class RedisMQService implements MQService {
    private static final String LOG_PREFIX = "[消息队列]";
    private final RedisTemplate<String, Object> redisTemplate;

    private final RedisMessageListenerContainer redisMessageListenerContainer;

    private final StreamMessageListenerContainer<String, MapRecord<String, String, String>> stringStreamMessageListenerContainer;

    private final Map<Long, MessageListener> listenerMap = new ConcurrentHashMap<>();

    /**
     * key - 订阅id，value - [ topic, group, subscription ]
     */
    private final Map<Long, Tuple3<String, String, Subscription>> topicGroupMap = new ConcurrentHashMap<>();

    @Override
    public void createQueue(String topic) {
        // redis不需要特别创建队列，直接push即可，预留该方法以供后续其他消息队列实现使用
    }

    @Override
    public <T> void createQueue(MQTopic<T> topic) {
        this.createQueue(topic.getTopic());
    }

    @Override
    public void push(String topic, Object message) throws JsonProcessingException {
        String messageBody = message instanceof CharSequence ? message.toString() : SfcMapperHolder.toJson(message);
        String key = MQTopicConstants.Prefix.STREAM_PREFIX + topic;
        RedisStreamCommands.XAddOptions options = RedisStreamCommands.XAddOptions.maxlen(4096).approximateTrimming(true);
        redisTemplate.opsForStream().add(key, Collections.singletonMap("msg", messageBody), options);
    }

    @Override
    public <T> void push(MQTopic<T> topic, T message) throws IOException {
        push(topic.getTopic(), message);
    }

    @Override
    public void destroyQueue(String topic) {
        redisTemplate.delete(MQTopicConstants.Prefix.STREAM_PREFIX + topic);
    }

    @Override
    public void destroyQueue(MQTopic<?> topic) {
        this.destroyQueue(topic.getTopic());
    }

    @Override
    public long subscribeMessageQueue(String topic, String group, Consumer<MQMessage> consumer) {
        return this.subscribeMessageQueue(topic, group, MQOffsetStrategy.AT_TAIL, null, consumer);
    }

    @Override
    public <T> long subscribeMessageQueue(MQTopic<T> topic, String group, Consumer<MQMessageRecord<T>> consumer) {
        return this.subscribeMessageQueue(topic, group, MQOffsetStrategy.AT_TAIL, null, consumer);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> long subscribeMessageQueue(MQTopic<T> topic, String group, MQOffsetStrategy offsetStrategy, @Nullable String offsetPoint, Consumer<MQMessageRecord<T>> consumer) {
        Class<?> clazz = SfcClassUtils.getTypeParameterBySuperClass(topic);
        return this.subscribeMessageQueue(topic.getTopic(), group, offsetStrategy, offsetPoint, mqMessage -> {
            consumer.accept(new MQMessageRecord<>(mqMessage.getTopic(), (T) SfcTypeUtils.convert(clazz, mqMessage.getBody())));
        });
    }

    @Override
    public long subscribeMessageQueue(String topic, String group, MQOffsetStrategy offsetStrategy, @Nullable String offsetPoint, Consumer<MQMessage> consumer) {
        ReadOffset offset;
        if (offsetStrategy == MQOffsetStrategy.AT_HEAD) {
            offset = ReadOffset.from("0-0");
        } else if (offsetStrategy == MQOffsetStrategy.AT_TAIL) {
            offset = ReadOffset.lastConsumed();
        } else {
            offset = ReadOffset.from(Objects.requireNonNull(offsetPoint, "offsetPoint不能为null"));
        }

        String key = MQTopicConstants.Prefix.STREAM_PREFIX + topic;
        this.ensureGroupExists(key, group);
        long id = SfcIdUtil.getId();
        Subscription subscription = stringStreamMessageListenerContainer.receive(
                org.springframework.data.redis.connection.stream.Consumer.from(group, id + ""),
                StreamOffset.create(key, offset),
                message -> {
                    if (isDummy(message)) {
                        return;
                    }
                    MQMessage msg = MQMessage.builder()
                            .topic(topic)
                            .body(message.getValue().get("msg"))
                            .build();
                    consumer.accept(msg);
                    redisTemplate.opsForStream().acknowledge(group, message);
                }
        );
        topicGroupMap.put(id, Tuples.of(topic, group, subscription));
        return id;
    }

    /**
     * 判断是否为仅用于创建流的dummy假消息
     */
    private boolean isDummy(MapRecord<String, String, String> message) {
        return "1".equals(message.getValue().get("_init"));
    }

    private void ensureGroupExists(String key, String group) {
        // 1. 检查 Key 是否存在，不存在则发送一个 dummy 消息触发 Key 创建
        if (!redisTemplate.hasKey(key)) {
            redisTemplate.opsForStream().add(key, Collections.singletonMap("_init", "1"));
        }
        // 2. 创建消费组，从头开始消费使用 "0-0"，从最新开始使用 "$"
        redisTemplate.opsForStream().createGroup(key, ReadOffset.from("0-0"), group);
        log.debug("{}新增对流{} 的订阅组: {}", LOG_PREFIX, key, group);
    }

    @Override
    public void unsubscribeMessageQueue(Long id) {
        Tuple3<String, String, Subscription> tuple = topicGroupMap.get(id);
        stringStreamMessageListenerContainer.remove(tuple.getT3());
        String key = MQTopicConstants.Prefix.STREAM_PREFIX + tuple.getT1();
        log.debug("{}移除对流{}的订阅组: {}", LOG_PREFIX, key, tuple.getT2());
        if (redisTemplate.hasKey(key)) {
            redisTemplate.opsForStream().destroyGroup(key, tuple.getT2());
        }
    }

    @Override
    public void sendBroadcast(String topic, Object msg) {
        // 广播消息的订阅端按原始 UTF-8 文本消费；若字符串交给 RedisTemplate 的 JSON 值序列化器，
        // 会被再包一层 JSON 字符串字面量（双重编码），导致 RPC 请求等文本消息解析失败。
        if (msg instanceof CharSequence text) {
            publishText(topic, text.toString());
            return;
        }
        redisTemplate.convertAndSend(topic, msg);
    }

    /**
     * 以原始文本形式发布广播消息，绕开 RedisTemplate 的 JSON 值序列化器。
     *
     * @param topic 主题
     * @param text  消息文本
     */
    private void publishText(String topic, String text) {
        redisTemplate.execute((RedisCallback<Long>) connection -> connection.publish(
                topic.getBytes(StandardCharsets.UTF_8),
                text.getBytes(StandardCharsets.UTF_8)
        ));
    }

    @Override
    public <T> void sendBroadcast(MQTopic<T> topic, T msg) {
        sendBroadcast(topic.getTopic(), msg);
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public <T> long subscribeBroadcast(MQTopic<T> topic, Consumer<MQMessageRecord<T>> consumer) {
        long id = SfcIdUtil.getId();
        Class<?> clazz = SfcClassUtils.getTypeParameterBySuperClass(topic);
        MessageListener listener = (message, pattern) -> {
            String bodyString = new String(message.getBody(), StandardCharsets.UTF_8);
            try {
                consumer.accept(new MQMessageRecord(
                        new String(message.getChannel(), StandardCharsets.UTF_8),
                        parseBroadcastBody(clazz, bodyString)
                ));
            } catch (IOException e) {
                log.error("{}消费消息出错", LOG_PREFIX, e);
            }
        };

        redisMessageListenerContainer.addMessageListener(listener, new PatternTopic(topic.getTopic()));
        listenerMap.put(id, listener);
        return id;
    }

    /**
     * 将广播消息体解析为目标类型。
     * <p>消息体可能是 JSON 文本（对象、数组或 JSON 字符串字面量，例如枚举会被序列化为
     * {@code "DATA_MOVING"}），也可能是简单类型的原始文本：JSON 形式统一交由 Jackson 解析，
     * 其余按简单类型转换处理。</p>
     *
     * @param targetType 目标类型
     * @param body       原始消息体
     * @param <T>        目标类型
     * @return 解析后的消息体
     * @throws IOException JSON 解析失败时抛出
     */
    @SuppressWarnings("unchecked")
    private <T> T parseBroadcastBody(Class<?> targetType, String body) throws IOException {
        if (body.isEmpty()) {
            return null;
        }
        char firstChar = body.charAt(0);
        if (firstChar == '{' || firstChar == '[' || firstChar == '"') {
            try {
                return (T) SfcMapperHolder.parseJson(body, targetType);
            } catch (IOException e) {
                if (!SfcTypeUtils.isSupportConvert(targetType)) {
                    throw e;
                }
            }
        }
        if (SfcTypeUtils.isSupportConvert(targetType)) {
            return (T) SfcTypeUtils.convert(targetType, body);
        }
        return (T) SfcMapperHolder.parseJson(body, targetType);
    }

    @Override
    public long subscribeBroadcast(String topic, Consumer<MQMessage> consumer) {
        long id = SfcIdUtil.getId();
        MessageListener listener = (message, pattern) -> consumer.accept(
                MQMessage.builder()
                        .topic(new String(message.getChannel(), StandardCharsets.UTF_8))
                        .body(new String(message.getBody(), StandardCharsets.UTF_8))
                        .build()
        );
        redisMessageListenerContainer.addMessageListener(listener, new PatternTopic(topic));
        listenerMap.put(id, listener);
        return id;
    }

    @Override
    public void unsubscribe(Long id) {
        MessageListener listener = listenerMap.remove(id);
        if (listener != null) {
            redisMessageListenerContainer.removeMessageListener(listener);
        }
    }
}
