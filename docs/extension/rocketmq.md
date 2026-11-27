# RocketMQ 消息队列

## 简介

`sfc-ext-rocketmq` 为咸鱼云提供基于 [Apache RocketMQ](https://rocketmq.apache.org/) 的 `MQService` 实现。

系统的 RPC、异步任务调度与日志推送、WebShell 等功能都依赖消息队列。单实例部署可以使用内置的 Redis 实现或
`sfc-ext-local-mq` 插件；多实例部署且不希望依赖 Redis 时，可以使用本插件接入 RocketMQ 集群。

## 启用方式

1. 将构建产物 `release/ext-available/sfc-ext-rocketmq.jar` 复制到程序运行目录的 `ext/` 下；
2. 设置消息队列实现为 `rocketmq`，并填写 NameServer 地址：

```yaml
sys:
  service:
    mq-provider: rocketmq
    rocketmq:
      name-server: 127.0.0.1:9876
```

等价的启动参数 / 环境变量：

```shell
MQ_PROVIDER=rocketmq
SYS_SERVICE_ROCKETMQ_NAME_SERVER=127.0.0.1:9876
```

> 只有 `sys.service.mq-provider=rocketmq` 时插件才会创建 `MQService`；只有 `sys.service.broadcast-provider=rocketmq` 时才会创建 `BroadcastService`。两者默认值均为 `redis`。
>
> 当前 RocketMQ 广播实现尚未支持，`BroadcastService` 的相关操作会抛出 `UnsupportedOperationException`；如需使用广播功能，请将 `broadcast-provider` 保持为 `redis` 或改为 `local`（仅单实例）。

## 配置项

配置前缀：`sys.service.rocketmq`

| 配置项                 | 默认值            | 说明                                                                  |
|---------------------|----------------|---------------------------------------------------------------------|
| `name-server`       | 空（**必填**）      | NameServer 地址，多个地址使用分号分隔，例如 `10.0.0.1:9876;10.0.0.2:9876`             |
| `name-prefix`       | `sfc`          | 主题与消费组名称前缀，避免与同一 RocketMQ 集群中的其他应用重名；为空时不添加                          |
| `producer-group`    | `sfc_producer` | 生产者组名                                                               |
| `queue-count`       | `4`            | `createQueue` 创建主题时指定的队列数量                                          |
| `send-timeout`      | `3000`         | 消息发送超时时间（毫秒）                                                        |
| `consume-thread-min` | `5`            | 消费者线程数下限                                                            |
| `consume-thread-max` | `20`           | 消费者线程数上限                                                            |
| `max-reconsume-times` | `3`          | 队列消息的最大重试消费次数，超过后进入 RocketMQ 死信队列                                   |
| `access-key`        | 空              | ACL AccessKey，需与 `secret-key` 同时配置才会启用 ACL 签名                        |
| `secret-key`        | 空              | ACL SecretKey                                                       |
| `admin-enabled`     | `true`         | 是否通过管理端接口创建与删除主题；关闭后依赖 Broker 的 `autoCreateTopicEnable` 或运维预先创建主题 |

## 语义说明

### 广播

`sendBroadcast` / `subscribeBroadcast` 使用 RocketMQ 的广播消费模式：

- 每个应用实例都会收到全量消息，适用于配置变更、节点上线、RPC 请求等事件；
- 每次进程启动都会使用新的客户端实例名，因此只消费订阅之后产生的新消息，不会回放应用停止期间的历史广播
  （避免重复执行过期的 RPC 请求）。

### 消息队列

`push` / `subscribeMessageQueue` 使用 RocketMQ 的集群消费模式：

- 相同消费组在多个实例之间竞争消费，消费位点由 RocketMQ 维护；
- 物理消费组名会追加主题名（`<name-prefix>_<group>_<topic>`），因为 RocketMQ 的订阅关系按「消费组 + 主题」维护；
- `AT_HEAD` / `AT_TAIL` 只在消费组首次创建、尚无历史位点时生效；已有位点时会从已提交的位点继续消费；
- RocketMQ 的消费位点不是可回溯的消息 ID，因此 `AT_CUSTOM` 的 `offsetPoint` 使用时间点，支持
  `yyyyMMddHHmmss` 以及 10 位（秒）/ 13 位（毫秒）Unix 时间戳。

### 主题与消费组名称

RocketMQ 只允许主题与消费组名称包含 `%`、`|`、字母、数字、下划线与中划线。系统内部的逻辑主题（如
`rpc_result:<id>`、`async_task_log/<id>`）会自动转换：

- 非法字符替换为 `_`；
- 名称发生变化或超长时追加原名称的哈希后缀，保证不同逻辑主题不会映射到同一个物理主题；
- 默认添加 `name-prefix` 前缀。

因此 RocketMQ 控制台中看到的主题名与系统内部的主题名不完全一致，例如 `rpc_result:123` 会显示为
`sfc_rpc_result_123-<hash>`。

## Broker 要求

- `createQueue` / `destroyQueue` 通过管理端接口创建、删除主题，需要客户端能够访问 Broker 与 NameServer，
  且 ACL 用户具备主题管理权限。若无法使用管理端接口，可设置 `admin-enabled: false`，并由运维预先创建主题
  或在 Broker 开启 `autoCreateTopicEnable=true`。
- 使用 ACL 时，`access-key` / `secret-key` 需具备生产者、消费者以及主题管理权限。
- 广播消费的消息位点保存在客户端本地（`~/.rocketmq_offsets`），请确保运行用户对用户主目录有写权限。
