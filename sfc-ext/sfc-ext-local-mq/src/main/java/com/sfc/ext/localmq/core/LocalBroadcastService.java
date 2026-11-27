package com.sfc.ext.localmq.core;

import com.sfc.common.utils.SfcClassUtils;
import com.sfc.common.utils.SfcTypeUtils;
import com.xiaotao.saltedfishcloud.model.MQMessage;
import com.xiaotao.saltedfishcloud.model.vo.MQMessageRecord;
import com.xiaotao.saltedfishcloud.service.message.broadcast.BroadcastService;
import com.xiaotao.saltedfishcloud.service.message.mq.Topic;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 基于单 JVM 内存结构的本地广播消息服务实现。
 * <p>
 * 该实现不提供跨进程、跨节点能力。
 */
public class LocalBroadcastService implements BroadcastService, AutoCloseable {
    /**
     * 广播订阅者 ID 生成器。
     */
    private final AtomicLong subscriberIdGenerator = new AtomicLong(1);

    /**
     * 服务生命周期监视器。
     */
    private final Object lifecycleMonitor = new Object();

    /**
     * 广播服务关闭状态。
     */
    private final AtomicBoolean shutdown = new AtomicBoolean(false);

    /**
     * 广播订阅注册中心。
     */
    private final LocalMQBroadcastRegistry broadcastRegistry = new LocalMQBroadcastRegistry();

    @Override
    public void sendBroadcast(String topic, Object msg) {
        broadcastRegistry.sendBroadcast(topic, msg);
    }

    @Override
    public <T> void sendBroadcast(Topic<T> topic, T msg) {
        sendBroadcast(topic.getTopic(), msg);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> long subscribeBroadcast(Topic<T> topic, Consumer<MQMessageRecord<T>> consumer) {
        Class<?> clazz = SfcClassUtils.getTypeParameterBySuperClass(topic);
        return subscribeBroadcast(topic.getTopic(), message -> consumer.accept(
                new MQMessageRecord<>(message.getTopic(), (T) SfcTypeUtils.convert(clazz, message.getBody()))
        ));
    }

    @Override
    public long subscribeBroadcast(String topic, Consumer<MQMessage> consumer) {
        synchronized (lifecycleMonitor) {
            ensureServiceRunning();
            long subscriberId = subscriberIdGenerator.getAndIncrement();
            broadcastRegistry.subscribe(topic, subscriberId, consumer);
            return subscriberId;
        }
    }

    @Override
    public void unsubscribe(Long id) {
        broadcastRegistry.unsubscribe(id);
    }

    /**
     * 显式关闭本地广播服务并释放相关资源。
     */
    public void shutdown() {
        if (!shutdown.compareAndSet(false, true)) {
            return;
        }
        synchronized (lifecycleMonitor) {
            broadcastRegistry.clear();
        }
    }

    @Override
    public void close() throws Exception {
        shutdown();
    }

    /**
     * 确保本地广播服务尚未关闭。
     */
    private void ensureServiceRunning() {
        if (shutdown.get()) {
            throw new IllegalStateException("本地广播服务已关闭，无法创建新的广播订阅");
        }
    }
}
