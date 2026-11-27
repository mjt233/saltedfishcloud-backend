package com.xiaotao.saltedfishcloud.service.mq;

@FunctionalInterface
public interface TopicProvider<T> {
    String getTopic();
}
