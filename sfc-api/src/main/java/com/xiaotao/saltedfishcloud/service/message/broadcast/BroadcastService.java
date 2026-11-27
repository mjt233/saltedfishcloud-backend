package com.xiaotao.saltedfishcloud.service.message.broadcast;

import com.xiaotao.saltedfishcloud.model.MQMessage;
import com.xiaotao.saltedfishcloud.model.vo.MQMessageRecord;
import com.xiaotao.saltedfishcloud.service.message.mq.Topic;

import java.util.function.Consumer;

/**
 * 系统集群广播消息服务
 */
public interface BroadcastService {

    /**
     * 发送消息广播。对于结构化的消息推荐使用 {@link #sendBroadcast(Topic, Object)}。
     * <p>消息体为 {@link CharSequence} 时按原始文本传输，不会再次做 JSON 序列化。</p>
     * @param topic 主题
     * @param msg   消息内容
     */
    void sendBroadcast(String topic, Object msg);

    /**
     * 发送消息广播
     * @param topic 主题
     * @param msg   消息内容
     */
    <T> void sendBroadcast(Topic<T> topic, T msg);

    /**
     * 订阅消息广播
     * @param topic 订阅主题
     * @param consumer  消费函数，
     * @return  订阅者id
     */
    <T> long subscribeBroadcast(Topic<T> topic, Consumer<MQMessageRecord<T>> consumer);

    /**
     * 订阅消息广播。对于结构化的消息推荐使用 {@link #subscribeBroadcast(Topic, Consumer)}
     * @param topic 订阅主题
     * @param consumer  消费函数
     * @return  订阅者id
     */
    long subscribeBroadcast(String topic, Consumer<MQMessage> consumer);

    /**
     * 取消订阅广播
     * @param id    订阅者id
     */
    void unsubscribe(Long id);
}
