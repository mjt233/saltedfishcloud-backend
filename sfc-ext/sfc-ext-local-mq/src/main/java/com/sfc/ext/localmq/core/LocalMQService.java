package com.sfc.ext.localmq.core;

import com.sfc.ext.localmq.config.LocalMQProperties;
import com.xiaotao.saltedfishcloud.enums.MQOffsetStrategy;
import com.xiaotao.saltedfishcloud.model.MQMessage;
import com.xiaotao.saltedfishcloud.model.vo.MQMessageRecord;
import com.xiaotao.saltedfishcloud.service.message.mq.MQService;
import com.xiaotao.saltedfishcloud.service.message.mq.Topic;
import com.sfc.common.utils.SfcClassUtils;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcTypeUtils;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 基于单 JVM 内存结构的本地消息队列服务实现。
 * <p>
 * 该实现支持广播与队列两种语义，但不提供跨进程、跨节点能力。
 */
public class LocalMQService implements MQService, AutoCloseable {
    /**
     * 队列订阅者 ID 生成器。
     */
    private final AtomicLong subscriberIdGenerator = new AtomicLong(1);

    /**
     * 本地队列服务关闭状态。
     */
    private final AtomicBoolean shutdown = new AtomicBoolean(false);

    /**
     * 本地队列协调器。
     */
    private final LocalMQQueueCoordinator queueCoordinator;

    /**
     * 创建本地消息队列服务。
     *
     */
    public LocalMQService(LocalMQProperties properties) {
        this.queueCoordinator = new LocalMQQueueCoordinator(subscriberIdGenerator, shutdown, properties);
    }

    /**
     * 创建本地消息队列服务。
     */
    public LocalMQService() {
        this.queueCoordinator = new LocalMQQueueCoordinator(subscriberIdGenerator, shutdown, new LocalMQProperties());
    }

    @Override
    public void createQueue(String topic) {
        queueCoordinator.createQueue(topic);
    }

    @Override
    public <T> void createQueue(Topic<T> topic) {
        createQueue(topic.getTopic());
    }

    @Override
    public void destroyQueue(String topic) {
        queueCoordinator.destroyQueue(topic);
    }

    @Override
    public void destroyQueue(Topic<?> topic) {
        destroyQueue(topic.getTopic());
    }

    @Override
    public long subscribeMessageQueue(String topic, String group, Consumer<MQMessage> consumer) {
        return subscribeMessageQueue(topic, group, MQOffsetStrategy.AT_TAIL, null, consumer);
    }

    @Override
    public <T> long subscribeMessageQueue(Topic<T> topic, String group, Consumer<MQMessageRecord<T>> consumer) {
        return subscribeMessageQueue(topic, group, MQOffsetStrategy.AT_TAIL, null, consumer);
    }

    @Override
    public long subscribeMessageQueue(String topic, String group, MQOffsetStrategy offsetStrategy, @Nullable String offsetPoint,
                                      Consumer<MQMessage> consumer) {
        return queueCoordinator.subscribeMessageQueue(topic, group, offsetStrategy, offsetPoint, consumer);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> long subscribeMessageQueue(Topic<T> topic, String group, MQOffsetStrategy offsetStrategy, @Nullable String offsetPoint,
                                          Consumer<MQMessageRecord<T>> consumer) {
        Class<T> clazz = (Class<T>) SfcClassUtils.getTypeParameterBySuperClass(topic);
        return subscribeMessageQueue(topic.getTopic(), group, offsetStrategy, offsetPoint, message -> consumer.accept(
                new MQMessageRecord<>(message.getTopic(), convertQueueMessageBody(clazz, message.getBody()))
        ));
    }

    @Override
    public void unsubscribeMessageQueue(Long id) {
        queueCoordinator.unsubscribeMessageQueue(id);
    }

    @Override
    public void push(String topic, Object message) throws IOException {
        queueCoordinator.push(topic, message);
    }

    @Override
    public <T> void push(Topic<T> topic, T message) throws IOException {
        push(topic.getTopic(), message);
    }

    /**
     * 显式关闭本地队列服务并释放相关资源。
     */
    public void shutdown() {
        if (!shutdown.compareAndSet(false, true)) {
            return;
        }
        queueCoordinator.shutdown();
    }

    @Override
    public void close() throws Exception {
        shutdown();
    }

    /**
     * 将队列消息转换为类型化消息体。
     *
     * @param targetType 目标类型
     * @param body 原始消息体
     * @param <T> 目标类型
     * @return 转换后的消息体
     */
    private <T> T convertQueueMessageBody(Class<T> targetType, Object body) {
        if (body == null) {
            return null;
        }
        try {
            if (SfcTypeUtils.isSupportConvert(targetType) || targetType.isAssignableFrom(body.getClass())) {
                return SfcTypeUtils.convert(targetType, body);
            }
            return SfcMapperHolder.parseAsJson(body, targetType);
        } catch (IOException e) {
            throw new IllegalStateException("无法将消息体转换为 " + targetType.getName(), e);
        }
    }
}
