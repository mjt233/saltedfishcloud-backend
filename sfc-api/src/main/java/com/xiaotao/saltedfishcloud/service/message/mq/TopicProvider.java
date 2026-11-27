package com.xiaotao.saltedfishcloud.service.message.mq;

@FunctionalInterface
public interface TopicProvider<T> {
    String getTopic();
}
