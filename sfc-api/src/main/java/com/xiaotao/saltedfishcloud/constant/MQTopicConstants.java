package com.xiaotao.saltedfishcloud.constant;

import com.xiaotao.saltedfishcloud.enums.ProtectLevel;
import com.xiaotao.saltedfishcloud.model.ClusterNodeInfo;
import com.xiaotao.saltedfishcloud.model.NameValueType;
import com.xiaotao.saltedfishcloud.service.message.mq.Topic;

/**
 * 消息队列订阅主题
 */
public interface MQTopicConstants {

    /**
     * 系统保护级别切换消息
     */
    Topic<ProtectLevel> PROTECT_LEVEL_SWITCH = new Topic<>(() -> "xyy_protect_level_switch") {};

    /**
     * 集群节点上线
     */
    Topic<ClusterNodeInfo> CLUSTER_NODE_ONLINE = new Topic<>(() -> "cluster_node_online") {};

    /**
     * 配置项出现变更
     */
    Topic<NameValueType<String>> CONFIG_CHANGE = new Topic<>(() -> "config_change") {};

    /**
     * 系统重启
     */
    String RESTART = "restart";

    /**
     * 前缀类型的消息主题
     */
    interface Prefix {

        /**
         * Redis Stream前缀
         */
        String STREAM_PREFIX = "stream_";
    }
}
