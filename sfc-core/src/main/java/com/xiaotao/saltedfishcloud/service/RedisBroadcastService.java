package com.xiaotao.saltedfishcloud.service;

import com.sfc.cloud.data.id.SfcIdUtil;
import com.sfc.common.utils.SfcClassUtils;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcTypeUtils;
import com.xiaotao.saltedfishcloud.model.MQMessage;
import com.xiaotao.saltedfishcloud.model.vo.MQMessageRecord;
import com.xiaotao.saltedfishcloud.service.message.broadcast.BroadcastService;
import com.xiaotao.saltedfishcloud.service.message.mq.Topic;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 基于 Redis Pub/Sub 的广播消息服务实现。
 */
@Slf4j
@RequiredArgsConstructor
public class RedisBroadcastService implements BroadcastService {
    private static final String LOG_PREFIX = "[消息队列]";

    private final RedisTemplate<String, Object> redisTemplate;

    private final RedisMessageListenerContainer redisMessageListenerContainer;

    private final Map<Long, MessageListener> listenerMap = new ConcurrentHashMap<>();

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
    public <T> void sendBroadcast(Topic<T> topic, T msg) {
        sendBroadcast(topic.getTopic(), msg);
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public <T> long subscribeBroadcast(Topic<T> topic, Consumer<MQMessageRecord<T>> consumer) {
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
