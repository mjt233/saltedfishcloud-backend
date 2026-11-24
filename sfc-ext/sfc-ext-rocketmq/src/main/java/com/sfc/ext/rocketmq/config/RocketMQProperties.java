package com.sfc.ext.rocketmq.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * RocketMQ 消息队列配置属性。
 * <p>
 * 仅当 {@code sys.service.mq-provider=rocketmq} 时生效。
 */
@Data
@ConfigurationProperties(prefix = "sys.service.rocketmq")
public class RocketMQProperties {

    /**
     * NameServer 地址，多个地址使用分号分隔，例如 {@code 127.0.0.1:9876}。
     */
    private String nameServer;

    /**
     * 主题与消费组名称前缀，用于避免与同一 RocketMQ 集群中的其他应用重名。为空时不添加前缀。
     */
    private String namePrefix = "sfc";

    /**
     * 生产者组名。
     */
    private String producerGroup = "sfc_producer";

    /**
     * 创建主题时指定的队列数量。
     */
    private int queueCount = 4;

    /**
     * 消息发送超时时间（毫秒）。
     */
    private int sendTimeout = 3000;

    /**
     * 消费者线程数下限。
     */
    private int consumeThreadMin = 5;

    /**
     * 消费者线程数上限。
     */
    private int consumeThreadMax = 20;

    /**
     * 队列消息的最大重试消费次数，超过后消息进入死信队列。
     */
    private int maxReconsumeTimes = 3;

    /**
     * ACL 访问密钥。与 {@link #secretKey} 同时配置时才启用 ACL 签名。
     */
    private String accessKey;

    /**
     * ACL 访问密钥对应的 SecretKey。
     */
    private String secretKey;

    /**
     * 是否启用管理端操作（创建与删除主题）。
     * <p>
     * 关闭后，{@code createQueue} 与 {@code destroyQueue} 不会调用 RocketMQ 管理接口，
     * 主题需要开启 Broker 的 {@code autoCreateTopicEnable} 或由运维提前创建。
     */
    private boolean adminEnabled = true;
}
