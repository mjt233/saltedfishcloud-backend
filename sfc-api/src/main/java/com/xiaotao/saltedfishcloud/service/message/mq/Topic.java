package com.xiaotao.saltedfishcloud.service.message.mq;

/**
 * 消息队列消息主题
 * @param <T>   该类主题的消息体类型
 */
public abstract class Topic<T> {
    protected final TopicProvider<T> provider;
    protected Topic(TopicProvider<T> provider) {
        this.provider = provider;
    }
    public String getTopic() {
        return this.provider.getTopic();
    }
}
