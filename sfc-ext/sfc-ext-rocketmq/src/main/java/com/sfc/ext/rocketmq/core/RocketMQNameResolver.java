package com.sfc.ext.rocketmq.core;

import com.sfc.common.utils.SfcStringUtils;

import java.util.regex.Pattern;

/**
 * RocketMQ 主题与消费组名称解析器。
 * <p>
 * RocketMQ 只允许主题与消费组名称包含 {@code %}、{@code |}、字母、数字、下划线与中划线，
 * 且主题长度不超过 127、消费组长度不超过 255。系统内部的逻辑主题（如
 * {@code rpc_result:<id>}、{@code async_task_log/<id>}）包含非法字符，因此需要转换为稳定的
 * 物理名称：将非法字符替换为下划线；名称发生变化时追加原名称的哈希后缀，避免
 * {@code rpc_result:1} 与 {@code rpc_result_1} 转换为同一主题。
 */
final class RocketMQNameResolver {

    /**
     * RocketMQ 主题名称最大长度。
     */
    private static final int MAX_TOPIC_LENGTH = 127;

    /**
     * RocketMQ 消费组名称最大长度。
     */
    private static final int MAX_GROUP_LENGTH = 255;

    /**
     * RocketMQ 主题与消费组名称中不允许出现的字符。
     */
    private static final Pattern ILLEGAL_CHARACTER = Pattern.compile("[^%|a-zA-Z0-9_-]");

    /**
     * 广播消费组名称后缀。
     */
    private static final String BROADCAST_GROUP_SUFFIX = "_BROADCAST";

    /**
     * 主题与消费组名称前缀。
     */
    private final String namePrefix;

    /**
     * 创建名称解析器。
     *
     * @param namePrefix 主题与消费组名称前缀，为空时不添加前缀
     */
    RocketMQNameResolver(String namePrefix) {
        this.namePrefix = SfcStringUtils.hasText(namePrefix) ? namePrefix.trim() : "";
    }

    /**
     * 将系统内部的逻辑主题名转换为 RocketMQ 合法且稳定的物理主题名。
     *
     * @param topic 逻辑主题名
     * @return 物理主题名
     */
    String topic(String topic) {
        return normalize(topic, MAX_TOPIC_LENGTH);
    }

    /**
     * 将系统内部的逻辑消费组名转换为 RocketMQ 合法且稳定的物理消费组名。
     * <p>
     * 物理消费组名会追加主题名：RocketMQ 的消费者实例按消费组注册，同一 JVM 内相同消费组不能
     * 订阅多个主题；同时 RocketMQ 的订阅关系本身也以「消费组 + 主题」为单位维护。
     *
     * @param group     逻辑消费组名
     * @param topicName 已转换的物理主题名
     * @return 物理消费组名
     */
    String consumerGroup(String group, String topicName) {
        return normalize(group + "_" + topicName, MAX_GROUP_LENGTH);
    }

    /**
     * 生成广播订阅使用的消费组名。
     * <p>
     * 同一主题的所有广播订阅者共用一个消费组，每个应用实例各自消费全量消息；
     * 组名附加 {@code _BROADCAST} 后缀，避免与业务队列消费组重名。
     *
     * @param topicName 已转换的物理主题名
     * @return 广播消费组名
     */
    String broadcastGroup(String topicName) {
        String group = topicName + BROADCAST_GROUP_SUFFIX;
        return group.length() <= MAX_GROUP_LENGTH ? group : normalize(group, MAX_GROUP_LENGTH);
    }

    /**
     * 规范化名称：添加前缀、替换非法字符、超长截断，并在必要时追加哈希后缀。
     *
     * @param rawName   原始名称
     * @param maxLength 最大长度
     * @return 规范化后的名称
     */
    private String normalize(String rawName, int maxLength) {
        if (!SfcStringUtils.hasText(rawName)) {
            throw new IllegalArgumentException("RocketMQ 主题或消费组名称不能为空");
        }
        String fullName = namePrefix.isEmpty() ? rawName : namePrefix + "_" + rawName;
        String sanitized = ILLEGAL_CHARACTER.matcher(fullName).replaceAll("_");
        boolean changed = !sanitized.equals(fullName);
        String hashSuffix = changed ? "-" + Integer.toHexString(fullName.hashCode()) : "";
        if (sanitized.length() + hashSuffix.length() > maxLength) {
            if (hashSuffix.isEmpty()) {
                hashSuffix = "-" + Integer.toHexString(fullName.hashCode());
            }
            sanitized = sanitized.substring(0, maxLength - hashSuffix.length());
        }
        return sanitized + hashSuffix;
    }
}
