package com.sfc.ext.rocketmq.core;

import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcClassUtils;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcStringUtils;
import com.sfc.common.utils.SfcTypeUtils;
import com.sfc.ext.rocketmq.config.RocketMQProperties;
import com.xiaotao.saltedfishcloud.enums.MQOffsetStrategy;
import com.xiaotao.saltedfishcloud.model.MQMessage;
import com.xiaotao.saltedfishcloud.model.vo.MQMessageRecord;
import com.xiaotao.saltedfishcloud.service.mq.MQService;
import com.xiaotao.saltedfishcloud.service.mq.MQTopic;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.acl.common.AclClientRPCHook;
import org.apache.rocketmq.acl.common.SessionCredentials;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.exception.MQBrokerException;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.MixAll;
import org.apache.rocketmq.common.TopicConfig;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.remoting.RPCHook;
import org.apache.rocketmq.remoting.exception.RemotingException;
import org.apache.rocketmq.remoting.protocol.body.ClusterInfo;
import org.apache.rocketmq.remoting.protocol.heartbeat.MessageModel;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExt;
import org.apache.rocketmq.tools.admin.api.BrokerOperatorResult;
import org.apache.rocketmq.tools.admin.common.AdminToolResult;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * 基于 Apache RocketMQ 的 {@link MQService} 实现。
 * <p>
 * 语义映射：
 * <ul>
 *     <li>广播：使用 RocketMQ 广播消费模式，每个应用实例都会收到全量消息；广播消费者使用本次进程
 *     启动时生成的独立客户端实例名，保证每次启动只消费启动之后的新消息。</li>
 *     <li>消息队列：使用 RocketMQ 集群消费模式，同一消费组在多实例间竞争消费，消费位点由
 *     RocketMQ 维护。</li>
 *     <li>主题与消费组名称会经过 {@link RocketMQNameResolver} 转换为 RocketMQ 合法名称。</li>
 * </ul>
 * <p>
 * 消息体为 {@link CharSequence} 时按原始文本发送，其余对象按 JSON 序列化发送。
 */
@Slf4j
public class RocketMQService implements MQService, AutoCloseable {

    /**
     * 日志前缀。
     */
    private static final String LOG_PREFIX = "[RocketMQ]";

    /**
     * RocketMQ 按时间戳回溯消费时使用的格式。
     */
    private static final DateTimeFormatter ROCKETMQ_TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /**
     * 订阅者 ID 生成器。
     */
    private final AtomicLong subscriberIdGenerator = new AtomicLong(1);

    /**
     * 插件配置属性。
     */
    private final RocketMQProperties properties;

    /**
     * 主题与消费组名称解析器。
     */
    private final RocketMQNameResolver nameResolver;

    /**
     * ACL 签名钩子，未配置访问密钥时为 null。
     */
    private final RPCHook rpcHook;

    /**
     * 本次进程启动的广播消费者客户端实例名。
     * <p>
     * 广播消息的消费位点保存在客户端本地，使用随进程启动生成的实例名可以避免应用重启后
     * 消费重启期间的历史广播消息（例如已经过期的 RPC 请求）。
     */
    private final String broadcastInstanceName;

    /**
     * 广播订阅映射：订阅者 ID -> 订阅信息。
     */
    private final Map<Long, BroadcastSubscription> broadcastSubscriptions = new ConcurrentHashMap<>();

    /**
     * 队列订阅映射：订阅者 ID -> 订阅信息。
     */
    private final Map<Long, QueueSubscription> queueSubscriptions = new ConcurrentHashMap<>();

    /**
     * 广播消费者映射：物理主题名 -> 消费者持有者。
     */
    private final Map<String, BroadcastConsumerHolder> broadcastConsumers = new ConcurrentHashMap<>();

    /**
     * 队列消费者映射：主题与消费组 -> 消费者持有者。
     */
    private final Map<QueueConsumerKey, QueueConsumerHolder> queueConsumers = new ConcurrentHashMap<>();

    /**
     * 生产者创建锁。
     */
    private final Object producerLock = new Object();

    /**
     * 管理端客户端创建锁。
     */
    private final Object adminLock = new Object();

    /**
     * 共享生产者，首次发送消息时创建。
     */
    private volatile DefaultMQProducer producer;

    /**
     * 共享管理端客户端，首次创建或销毁主题时创建。
     */
    private volatile DefaultMQAdminExt admin;

    /**
     * 服务是否已关闭。
     */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 创建 RocketMQ 消息队列服务。
     *
     * @param properties 插件配置属性
     */
    public RocketMQService(RocketMQProperties properties) {
        this.properties = properties;
        this.nameResolver = new RocketMQNameResolver(properties.getNamePrefix());
        this.broadcastInstanceName = "sfc-broadcast-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        if (SfcStringUtils.hasText(properties.getAccessKey()) && SfcStringUtils.hasText(properties.getSecretKey())) {
            this.rpcHook = new AclClientRPCHook(new SessionCredentials(
                    properties.getAccessKey().trim(),
                    properties.getSecretKey().trim()
            ));
        } else {
            this.rpcHook = null;
        }
    }

    @Override
    public void sendBroadcast(String topic, Object msg) {
        ensureServiceRunning();
        String payload;
        try {
            payload = encodeMessage(msg);
        } catch (IOException e) {
            throw new SfcJsonException(500, "序列化广播消息失败: " + e.getMessage());
        }
        try {
            sendMessage(nameResolver.topic(topic), payload);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("发送 RocketMQ 广播消息被中断: topic=" + topic, e);
        } catch (MQClientException | RemotingException | MQBrokerException e) {
            throw new IllegalStateException("发送 RocketMQ 广播消息失败: topic=" + topic, e);
        }
    }

    @Override
    public <T> void sendBroadcast(MQTopic<T> topic, T msg) {
        sendBroadcast(topic.getTopic(), msg);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> long subscribeBroadcast(MQTopic<T> topic, Consumer<MQMessageRecord<T>> consumer) {
        Class<T> clazz = (Class<T>) SfcClassUtils.getTypeParameterBySuperClass(topic);
        return subscribeBroadcast(topic.getTopic(), message -> consumer.accept(
                new MQMessageRecord<>(message.getTopic(), decodeMessage(clazz, (String) message.getBody()))
        ));
    }

    @Override
    public long subscribeBroadcast(String topic, Consumer<MQMessage> consumer) {
        ensureServiceRunning();
        // 提前确保主题存在：消费者在主题创建前启动时，RocketMQ 可能把起始位点计算为“最新”，漏掉随后产生的消息
        createQueue(topic);
        String topicName = nameResolver.topic(topic);
        long subscriberId = subscriberIdGenerator.getAndIncrement();
        BroadcastSubscription subscription = new BroadcastSubscription(subscriberId, topic, topicName, consumer);
        synchronized (broadcastConsumers) {
            ensureServiceRunning();
            BroadcastConsumerHolder holder = broadcastConsumers.get(topicName);
            if (holder == null) {
                holder = createBroadcastConsumer(topicName);
                broadcastConsumers.put(topicName, holder);
            }
            holder.add(subscription);
        }
        broadcastSubscriptions.put(subscriberId, subscription);
        return subscriberId;
    }

    @Override
    public void unsubscribe(Long id) {
        BroadcastSubscription subscription = broadcastSubscriptions.remove(id);
        if (subscription == null) {
            return;
        }
        synchronized (broadcastConsumers) {
            BroadcastConsumerHolder holder = broadcastConsumers.get(subscription.topicName());
            if (holder == null) {
                return;
            }
            holder.remove(subscription);
            if (holder.isEmpty()) {
                broadcastConsumers.remove(subscription.topicName());
                holder.shutdown();
            }
        }
    }

    @Override
    public void createQueue(String topic) {
        ensureServiceRunning();
        if (!properties.isAdminEnabled()) {
            return;
        }
        String topicName = nameResolver.topic(topic);
        try {
            int queueCount = Math.max(properties.getQueueCount(), 1);
            DefaultMQAdminExt adminExt = getAdmin();
            Set<String> brokerAddresses = getMasterBrokerAddresses(adminExt);
            if (brokerAddresses.isEmpty()) {
                log.warn("{}未发现可用的 Broker，跳过创建主题 {}", LOG_PREFIX, topicName);
                return;
            }
            TopicConfig topicConfig = new TopicConfig(topicName);
            topicConfig.setReadQueueNums(queueCount);
            topicConfig.setWriteQueueNums(queueCount);
            for (String brokerAddress : brokerAddresses) {
                try {
                    adminExt.createAndUpdateTopicConfig(brokerAddress, topicConfig);
                } catch (Exception e) {
                    log.warn("{}在 Broker {} 上创建主题 {} 失败: {}", LOG_PREFIX, brokerAddress, topicName, e.getMessage());
                }
            }
            log.debug("{}已创建主题 {}，队列数 {}", LOG_PREFIX, topicName, queueCount);
        } catch (Exception e) {
            log.warn("{}创建主题 {} 失败，将依赖 Broker 自动创建主题: {}", LOG_PREFIX, topicName, e.getMessage());
        }
    }

    @Override
    public <T> void createQueue(MQTopic<T> topic) {
        createQueue(topic.getTopic());
    }

    @Override
    public void destroyQueue(String topic) {
        ensureServiceRunning();
        if (!properties.isAdminEnabled()) {
            return;
        }
        String topicName = nameResolver.topic(topic);
        try {
            DefaultMQAdminExt adminExt = getAdmin();
            Set<String> brokerAddresses = getMasterBrokerAddresses(adminExt);
            if (!brokerAddresses.isEmpty()) {
                AdminToolResult<BrokerOperatorResult> result = adminExt.deleteTopicInBrokerConcurrent(brokerAddresses, topicName);
                if (!result.isSuccess()) {
                    log.warn("{}删除主题 {} 的 Broker 数据失败: {}", LOG_PREFIX, topicName, result.getErrorMsg());
                }
            }
            List<String> nameServerAddressList = adminExt.getNameServerAddressList();
            if (nameServerAddressList != null && !nameServerAddressList.isEmpty()) {
                adminExt.deleteTopicInNameServer(new HashSet<>(nameServerAddressList), topicName);
            }
            log.debug("{}已删除主题 {}", LOG_PREFIX, topicName);
        } catch (Exception e) {
            log.warn("{}删除主题 {} 失败: {}", LOG_PREFIX, topicName, e.getMessage());
        }
    }

    @Override
    public void destroyQueue(MQTopic<?> topic) {
        destroyQueue(topic.getTopic());
    }

    @Override
    public long subscribeMessageQueue(String topic, String group, Consumer<MQMessage> consumer) {
        return subscribeMessageQueue(topic, group, MQOffsetStrategy.AT_TAIL, null, consumer);
    }

    @Override
    public <T> long subscribeMessageQueue(MQTopic<T> topic, String group, Consumer<MQMessageRecord<T>> consumer) {
        return subscribeMessageQueue(topic, group, MQOffsetStrategy.AT_TAIL, null, consumer);
    }

    @Override
    public long subscribeMessageQueue(String topic, String group, MQOffsetStrategy offsetStrategy,
                                      @Nullable String offsetPoint, Consumer<MQMessage> consumer) {
        ensureServiceRunning();
        // 提前确保主题存在，避免消费者在主题创建前启动时把 AT_TAIL 的起始位点计算为“最新”而漏消息
        createQueue(topic);
        String topicName = nameResolver.topic(topic);
        String groupName = nameResolver.consumerGroup(group, topicName);
        QueueConsumerKey key = new QueueConsumerKey(topicName, groupName);
        long subscriberId = subscriberIdGenerator.getAndIncrement();
        QueueSubscription subscription = new QueueSubscription(subscriberId, topic, topicName, key, consumer);
        synchronized (queueConsumers) {
            ensureServiceRunning();
            QueueConsumerHolder holder = queueConsumers.get(key);
            if (holder == null) {
                holder = createQueueConsumer(topicName, groupName, offsetStrategy, offsetPoint);
                queueConsumers.put(key, holder);
            }
            holder.add(subscription);
        }
        queueSubscriptions.put(subscriberId, subscription);
        return subscriberId;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> long subscribeMessageQueue(MQTopic<T> topic, String group, MQOffsetStrategy offsetStrategy,
                                          @Nullable String offsetPoint, Consumer<MQMessageRecord<T>> consumer) {
        Class<T> clazz = (Class<T>) SfcClassUtils.getTypeParameterBySuperClass(topic);
        return subscribeMessageQueue(topic.getTopic(), group, offsetStrategy, offsetPoint, message -> consumer.accept(
                new MQMessageRecord<>(message.getTopic(), decodeMessage(clazz, (String) message.getBody()))
        ));
    }

    @Override
    public void unsubscribeMessageQueue(Long id) {
        QueueSubscription subscription = queueSubscriptions.remove(id);
        if (subscription == null) {
            return;
        }
        synchronized (queueConsumers) {
            QueueConsumerHolder holder = queueConsumers.get(subscription.key());
            if (holder == null) {
                return;
            }
            holder.remove(subscription);
            if (holder.isEmpty()) {
                queueConsumers.remove(subscription.key());
                holder.shutdown();
            }
        }
    }

    @Override
    public void push(String topic, Object message) throws IOException {
        ensureServiceRunning();
        String payload = encodeMessage(message);
        try {
            sendMessage(nameResolver.topic(topic), payload);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("发送 RocketMQ 队列消息被中断: topic=" + topic, e);
        } catch (MQClientException | RemotingException | MQBrokerException e) {
            throw new IOException("发送 RocketMQ 队列消息失败: topic=" + topic, e);
        }
    }

    @Override
    public <T> void push(MQTopic<T> topic, T message) throws IOException {
        push(topic.getTopic(), message);
    }

    /**
     * 关闭消息队列服务，释放生产者、消费者与管理端客户端。
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        synchronized (broadcastConsumers) {
            broadcastConsumers.values().forEach(BroadcastConsumerHolder::shutdown);
            broadcastConsumers.clear();
        }
        broadcastSubscriptions.clear();
        synchronized (queueConsumers) {
            queueConsumers.values().forEach(QueueConsumerHolder::shutdown);
            queueConsumers.clear();
        }
        queueSubscriptions.clear();
        synchronized (producerLock) {
            if (producer != null) {
                producer.shutdown();
                producer = null;
            }
        }
        synchronized (adminLock) {
            if (admin != null) {
                admin.shutdown();
                admin = null;
            }
        }
        log.info("{}RocketMQ 消息队列服务已关闭", LOG_PREFIX);
    }

    /**
     * 创建广播消费者。
     *
     * @param topicName 物理主题名
     * @return 广播消费者持有者
     */
    private BroadcastConsumerHolder createBroadcastConsumer(String topicName) {
        String groupName = nameResolver.broadcastGroup(topicName);
        BroadcastConsumerHolder holder = new BroadcastConsumerHolder(topicName);
        DefaultMQPushConsumer consumer = createConsumer(groupName);
        consumer.setInstanceName(broadcastInstanceName);
        consumer.setMessageModel(MessageModel.BROADCASTING);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
        consumer.setConsumeMessageBatchMaxSize(1);
        try {
            consumer.subscribe(topicName, "*");
            consumer.registerMessageListener((MessageListenerConcurrently) (messages, context) -> {
                for (MessageExt message : messages) {
                    holder.dispatch(message);
                }
                return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
            });
            consumer.start();
        } catch (MQClientException e) {
            consumer.shutdown();
            throw new IllegalStateException("启动 RocketMQ 广播消费者失败: topic=" + topicName + ", group=" + groupName, e);
        }
        holder.setConsumer(consumer);
        log.info("{}已订阅广播主题 {}（消费组 {}）", LOG_PREFIX, topicName, groupName);
        return holder;
    }

    /**
     * 创建队列消费者。
     *
     * @param topicName      物理主题名
     * @param groupName      物理消费组名
     * @param offsetStrategy 偏移策略
     * @param offsetPoint    偏移点
     * @return 队列消费者持有者
     */
    private QueueConsumerHolder createQueueConsumer(String topicName, String groupName,
                                                    MQOffsetStrategy offsetStrategy, @Nullable String offsetPoint) {
        QueueConsumerKey key = new QueueConsumerKey(topicName, groupName);
        QueueConsumerHolder holder = new QueueConsumerHolder(key);
        DefaultMQPushConsumer consumer = createConsumer(groupName);
        consumer.setMessageModel(MessageModel.CLUSTERING);
        consumer.setConsumeFromWhere(resolveConsumeFromWhere(offsetStrategy, offsetPoint, topicName));
        if (offsetStrategy == MQOffsetStrategy.AT_CUSTOM) {
            consumer.setConsumeTimestamp(parseConsumeTimestamp(topicName, offsetPoint));
        }
        consumer.setMaxReconsumeTimes(properties.getMaxReconsumeTimes());
        consumer.setConsumeMessageBatchMaxSize(1);
        try {
            consumer.subscribe(topicName, "*");
            consumer.registerMessageListener((MessageListenerConcurrently) (messages, context) -> {
                for (MessageExt message : messages) {
                    if (!holder.dispatch(message)) {
                        return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                    }
                }
                return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
            });
            consumer.start();
        } catch (MQClientException e) {
            consumer.shutdown();
            throw new IllegalStateException("启动 RocketMQ 队列消费者失败: topic=" + topicName + ", group=" + groupName, e);
        }
        holder.setConsumer(consumer);
        log.info("{}已订阅队列主题 {}（消费组 {}，偏移策略 {}）", LOG_PREFIX, topicName, groupName, offsetStrategy);
        return holder;
    }

    /**
     * 创建消费者并应用通用配置。
     *
     * @param groupName 物理消费组名
     * @return 消费者实例
     */
    private DefaultMQPushConsumer createConsumer(String groupName) {
        DefaultMQPushConsumer consumer = rpcHook == null
                ? new DefaultMQPushConsumer(groupName)
                : new DefaultMQPushConsumer(groupName, rpcHook);
        consumer.setNamesrvAddr(properties.getNameServer());
        consumer.setConsumeThreadMin(properties.getConsumeThreadMin());
        consumer.setConsumeThreadMax(Math.max(properties.getConsumeThreadMax(), properties.getConsumeThreadMin()));
        return consumer;
    }

    /**
     * 根据系统偏移策略解析 RocketMQ 的消费起点。
     *
     * @param offsetStrategy 偏移策略
     * @param offsetPoint    偏移点，仅 {@link MQOffsetStrategy#AT_CUSTOM} 使用
     * @param topicName      物理主题名
     * @return RocketMQ 消费起点
     */
    private ConsumeFromWhere resolveConsumeFromWhere(MQOffsetStrategy offsetStrategy, @Nullable String offsetPoint,
                                                     String topicName) {
        if (offsetStrategy == null || offsetStrategy == MQOffsetStrategy.AT_TAIL) {
            return ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET;
        }
        if (offsetStrategy == MQOffsetStrategy.AT_HEAD) {
            return ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET;
        }
        if (offsetStrategy == MQOffsetStrategy.AT_CUSTOM) {
            if (!SfcStringUtils.hasText(offsetPoint)) {
                throw new IllegalArgumentException("主题 " + topicName + " 使用 AT_CUSTOM 偏移策略时 offsetPoint 不能为空");
            }
            return ConsumeFromWhere.CONSUME_FROM_TIMESTAMP;
        }
        throw new IllegalArgumentException("不支持的 RocketMQ 偏移策略: " + offsetStrategy);
    }

    /**
     * 将偏移点解析为 RocketMQ 时间戳字符串。
     * <p>
     * RocketMQ 的消费者位点不是可回溯的消息 ID，因此 {@code offsetPoint} 支持以下格式：
     * <ul>
     *     <li>{@code yyyyMMddHHmmss}，直接作为消费时间点；</li>
     *     <li>10 位或 13 位数字，按秒级/毫秒级 Unix 时间戳解析。</li>
     * </ul>
     *
     * @param topicName   物理主题名
     * @param offsetPoint 偏移点
     * @return RocketMQ 时间戳字符串
     */
    private String parseConsumeTimestamp(String topicName, String offsetPoint) {
        String value = offsetPoint == null ? "" : offsetPoint.trim();
        if (value.matches("\\d{14}")) {
            return value;
        }
        long epochMillis;
        try {
            if (value.matches("\\d{13}")) {
                epochMillis = Long.parseLong(value);
            } else if (value.matches("\\d{10}")) {
                epochMillis = Long.parseLong(value) * 1000L;
            } else {
                throw new IllegalArgumentException("主题 " + topicName + " 的 offsetPoint 不是合法的 RocketMQ 时间点: " + offsetPoint);
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("主题 " + topicName + " 的 offsetPoint 不是合法的 RocketMQ 时间点: " + offsetPoint, e);
        }
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault())
                .format(ROCKETMQ_TIMESTAMP_FORMATTER);
    }

    /**
     * 获取 NameServer 上所有 Broker 的主节点地址。
     *
     * @param adminExt 管理端客户端
     * @return Broker 主节点地址集合，无法获取集群信息时返回空集合
     * @throws Exception 获取集群信息失败
     */
    private Set<String> getMasterBrokerAddresses(DefaultMQAdminExt adminExt) throws Exception {
        ClusterInfo clusterInfo = adminExt.examineBrokerClusterInfo();
        if (clusterInfo == null) {
            return Collections.emptySet();
        }
        return clusterInfo.getBrokerAddrTable().values().stream()
                .map(brokerData -> brokerData.getBrokerAddrs().get(MixAll.MASTER_ID))
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    /**
     * 获取或创建共享生产者。
     *
     * @return 已启动的生产者
     * @throws MQClientException 生产者启动失败
     */
    private DefaultMQProducer getProducer() throws MQClientException {
        ensureServiceRunning();
        DefaultMQProducer current = producer;
        if (current != null) {
            return current;
        }
        synchronized (producerLock) {
            ensureServiceRunning();
            if (producer != null) {
                return producer;
            }
            DefaultMQProducer created = rpcHook == null
                    ? new DefaultMQProducer(properties.getProducerGroup())
                    : new DefaultMQProducer(properties.getProducerGroup(), rpcHook);
            created.setNamesrvAddr(properties.getNameServer());
            created.setSendMsgTimeout(properties.getSendTimeout());
            try {
                created.start();
            } catch (MQClientException e) {
                created.shutdown();
                throw e;
            }
            producer = created;
            log.info("{}生产者已启动，NameServer: {}", LOG_PREFIX, properties.getNameServer());
            return created;
        }
    }

    /**
     * 获取或创建共享管理端客户端。
     *
     * @return 已启动的管理端客户端
     * @throws MQClientException 管理端客户端启动失败
     */
    private DefaultMQAdminExt getAdmin() throws MQClientException {
        ensureServiceRunning();
        DefaultMQAdminExt current = admin;
        if (current != null) {
            return current;
        }
        synchronized (adminLock) {
            ensureServiceRunning();
            if (admin != null) {
                return admin;
            }
            DefaultMQAdminExt created = rpcHook == null
                    ? new DefaultMQAdminExt()
                    : new DefaultMQAdminExt(rpcHook);
            created.setNamesrvAddr(properties.getNameServer());
            try {
                created.start();
            } catch (MQClientException e) {
                created.shutdown();
                throw e;
            }
            admin = created;
            return created;
        }
    }

    /**
     * 发送消息到 RocketMQ。
     *
     * @param topicName 物理主题名
     * @param payload   消息文本
     * @throws MQClientException  客户端异常
     * @throws RemotingException  网络异常
     * @throws MQBrokerException  Broker 异常
     * @throws InterruptedException 发送被中断
     */
    private void sendMessage(String topicName, String payload)
            throws MQClientException, RemotingException, MQBrokerException, InterruptedException {
        getProducer().send(new Message(topicName, payload.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * 序列化消息体：字符串按原始文本传输，其余对象按 JSON 序列化。
     *
     * @param message 消息内容
     * @return 消息文本
     * @throws IOException JSON 序列化失败
     */
    private String encodeMessage(Object message) throws IOException {
        return message instanceof CharSequence text ? text.toString() : SfcMapperHolder.toJson(message);
    }

    /**
     * 将消息文本解析为目标类型。
     *
     * @param targetType 目标类型
     * @param body       消息文本
     * @param <T>        目标类型
     * @return 解析后的消息体，消息文本为空时返回 null
     */
    private <T> T decodeMessage(Class<T> targetType, String body) {
        if (body == null || body.isEmpty()) {
            return null;
        }
        char firstChar = body.charAt(0);
        if (firstChar == '{' || firstChar == '[' || firstChar == '"') {
            try {
                return SfcMapperHolder.parseJson(body, targetType);
            } catch (IOException e) {
                if (!SfcTypeUtils.isSupportConvert(targetType)) {
                    throw new SfcJsonException(500, "解析 RocketMQ 消息体失败: " + e.getMessage());
                }
            }
        }
        if (SfcTypeUtils.isSupportConvert(targetType)) {
            return SfcTypeUtils.convert(targetType, body);
        }
        try {
            return SfcMapperHolder.parseJson(body, targetType);
        } catch (IOException e) {
            throw new SfcJsonException(500, "解析 RocketMQ 消息体失败: " + e.getMessage());
        }
    }

    /**
     * 确保服务尚未关闭。
     */
    private void ensureServiceRunning() {
        if (closed.get()) {
            throw new IllegalStateException("RocketMQ 消息队列服务已关闭");
        }
    }

    /**
     * 广播订阅信息。
     *
     * @param id        订阅者 ID
     * @param topic     系统内部的逻辑主题名
     * @param topicName 物理主题名
     * @param consumer  消费函数
     */
    private record BroadcastSubscription(long id, String topic, String topicName, Consumer<MQMessage> consumer) {
    }

    /**
     * 队列订阅信息。
     *
     * @param id        订阅者 ID
     * @param topic     系统内部的逻辑主题名
     * @param topicName 物理主题名
     * @param key       队列消费者键
     * @param consumer  消费函数
     */
    private record QueueSubscription(long id, String topic, String topicName, QueueConsumerKey key,
                                     Consumer<MQMessage> consumer) {
    }

    /**
     * 队列消费者键。
     *
     * @param topicName 物理主题名
     * @param groupName 物理消费组名
     */
    private record QueueConsumerKey(String topicName, String groupName) {
    }

    /**
     * 广播消费者持有者。
     * <p>
     * 同一主题在同一个应用实例内只创建一个 RocketMQ 消费者，消息会分发给该主题的所有本地订阅者。
     */
    private final class BroadcastConsumerHolder {

        /**
         * 物理主题名。
         */
        private final String topicName;

        /**
         * 本地订阅者列表。
         */
        private final List<BroadcastSubscription> subscriptions = new CopyOnWriteArrayList<>();

        /**
         * RocketMQ 消费者。
         */
        private volatile DefaultMQPushConsumer consumer;

        /**
         * 创建广播消费者持有者。
         *
         * @param topicName 物理主题名
         */
        private BroadcastConsumerHolder(String topicName) {
            this.topicName = topicName;
        }

        /**
         * 添加本地订阅者。
         *
         * @param subscription 订阅信息
         */
        private void add(BroadcastSubscription subscription) {
            subscriptions.add(subscription);
        }

        /**
         * 移除本地订阅者。
         *
         * @param subscription 订阅信息
         */
        private void remove(BroadcastSubscription subscription) {
            subscriptions.remove(subscription);
        }

        /**
         * 判断是否已无本地订阅者。
         *
         * @return 无订阅者时返回 true
         */
        private boolean isEmpty() {
            return subscriptions.isEmpty();
        }

        /**
         * 设置 RocketMQ 消费者。
         *
         * @param consumer 消费者
         */
        private void setConsumer(DefaultMQPushConsumer consumer) {
            this.consumer = consumer;
        }

        /**
         * 关闭 RocketMQ 消费者。
         */
        private void shutdown() {
            DefaultMQPushConsumer current = consumer;
            if (current != null) {
                current.shutdown();
            }
        }

        /**
         * 将消息分发给所有本地订阅者。
         * <p>
         * 广播模式下单个订阅者消费失败不会影响其他订阅者，也不会触发重试。
         *
         * @param message RocketMQ 消息
         */
        private void dispatch(MessageExt message) {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            for (BroadcastSubscription subscription : subscriptions) {
                try {
                    subscription.consumer().accept(MQMessage.builder()
                            .topic(subscription.topic())
                            .body(body)
                            .build());
                } catch (Exception e) {
                    log.error("{}广播主题 {} 的订阅者 {} 消费消息失败", LOG_PREFIX, topicName, subscription.id(), e);
                }
            }
        }
    }

    /**
     * 队列消费者持有者。
     * <p>
     * 同一主题与消费组在同一个应用实例内只创建一个 RocketMQ 消费者；消息在本地订阅者之间
     * 轮询分发，模拟同一消费组内竞争消费的语义。
     */
    private final class QueueConsumerHolder {

        /**
         * 队列消费者键。
         */
        private final QueueConsumerKey key;

        /**
         * 本地订阅者列表。
         */
        private final List<QueueSubscription> subscriptions = new CopyOnWriteArrayList<>();

        /**
         * 本地订阅者轮询下标。
         */
        private final AtomicInteger dispatchIndex = new AtomicInteger();

        /**
         * RocketMQ 消费者。
         */
        private volatile DefaultMQPushConsumer consumer;

        /**
         * 创建队列消费者持有者。
         *
         * @param key 队列消费者键
         */
        private QueueConsumerHolder(QueueConsumerKey key) {
            this.key = key;
        }

        /**
         * 添加本地订阅者。
         *
         * @param subscription 订阅信息
         */
        private void add(QueueSubscription subscription) {
            subscriptions.add(subscription);
        }

        /**
         * 移除本地订阅者。
         *
         * @param subscription 订阅信息
         */
        private void remove(QueueSubscription subscription) {
            subscriptions.remove(subscription);
        }

        /**
         * 判断是否已无本地订阅者。
         *
         * @return 无订阅者时返回 true
         */
        private boolean isEmpty() {
            return subscriptions.isEmpty();
        }

        /**
         * 设置 RocketMQ 消费者。
         *
         * @param consumer 消费者
         */
        private void setConsumer(DefaultMQPushConsumer consumer) {
            this.consumer = consumer;
        }

        /**
         * 关闭 RocketMQ 消费者。
         */
        private void shutdown() {
            DefaultMQPushConsumer current = consumer;
            if (current != null) {
                current.shutdown();
            }
        }

        /**
         * 将消息分发给下一个本地订阅者。
         *
         * @param message RocketMQ 消息
         * @return 消费成功返回 true；消费失败返回 false，由 RocketMQ 重新投递
         */
        private boolean dispatch(MessageExt message) {
            QueueSubscription subscription = nextSubscription();
            if (subscription == null) {
                return true;
            }
            try {
                String body = new String(message.getBody(), StandardCharsets.UTF_8);
                subscription.consumer().accept(MQMessage.builder()
                        .topic(subscription.topic())
                        .body(body)
                        .build());
                return true;
            } catch (Exception e) {
                log.error("{}队列主题 {} 的消费组 {} 消费消息失败，稍后将重试",
                        LOG_PREFIX, key.topicName(), key.groupName(), e);
                return false;
            }
        }

        /**
         * 按轮询方式选择下一个本地订阅者。
         *
         * @return 本地订阅者，无订阅者时返回 null
         */
        @Nullable
        private QueueSubscription nextSubscription() {
            int size = subscriptions.size();
            if (size == 0) {
                return null;
            }
            return subscriptions.get(Math.floorMod(dispatchIndex.getAndIncrement(), size));
        }
    }
}
