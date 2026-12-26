# 附属存储（AttachStorage）使用说明

本文面向开发手册，介绍附属存储（AttachStorage）的定位、架构和使用方式。

## 概述

附属存储（`AttachStorage`）提供了一种轻量级的文件存储抽象，适用于**不适合通过主文件系统管理的辅助数据**，例如：

- 缩略图缓存
- 用户头像
- 断点续传分片
- 视频字幕缓存
- 快速分享临时文件

所有附属存储文件被限制在 `sys.store.root/attach/<storageDomainId>` 目录下，即使调用方传入 `.` 或 `..` 也不允许越过该目录。

## 架构

| 组件                            | 说明                                                            |
|-------------------------------|---------------------------------------------------------------|
| `AttachStorage`               | 存储操作接口，提供 `getFile`、`saveFile`、`delete`、`listFiles` 等方法       |
| `AttachStorageManager`        | 存储域管理器，负责注册和获取存储域                                             |
| `DefaultAttachStorageManager` | 默认实现（Spring `@Component`），维护内置定义注册表、外部定义缓存和存储实例缓存 |
| `DefaultAttachStorage`        | 默认存储实现（非 Spring Bean），由 `DefaultAttachStorageManager` 按需创建    |

- 接口定义：`sfc-api/.../service/file/store/attach/AttachStorage.java`
- 管理器接口：`sfc-api/.../service/file/store/attach/AttachStorageManager.java`
- 默认实现：`sfc-core/.../service/file/store/attach/DefaultAttachStorageManager.java`
- 存储实现：`sfc-core/.../service/file/store/attach/DefaultAttachStorage.java`

## 使用方式

### 1) 使用 `@AttachStorageInject` 注解（推荐）

在 Spring Bean 的 `AttachStorage` 类型字段上添加注解即可，不需要手动注册或调用 `getStorage`：

```java

@Service
public class ExampleService {

    @AttachStorageInject(value = "my_domain", name = "示例存储域")
    private AttachStorage myStorage;

    public void doSomething() throws IOException {
        myStorage.saveFile("test.txt", resource);
        Resource file = myStorage.getFile("test.txt").orElse(null);
    }
}
```

注解参数：

| 参数            | 必填 | 说明                    |
|---------------|----|-----------------------|
| `value`       | 是  | 存储域唯一标识               |
| `name`        | 否  | 显示名称，未指定时默认等于 `value` |
| `description` | 否  | 描述信息                  |

注入由 `AttachStorageInjectProcessor`（`BeanPostProcessor`）自动完成，它依赖 `AttachStorageManager` 进行注册和获取。

### 2) 编程式使用（不推荐）

```java

@Service
public class ExampleService {

    private AttachStorage myStorage;

    public ExampleService(AttachStorageManager attachStorageManager) {
        attachStorageManager.registerStorageDomain(
                AttachStorageDomainDefinition.builder()
                        .id("my_domain")
                        .name("示例存储域")
                        .build()
        );
        myStorage = attachStorageManager.getStorage("my_domain");
    }
}
```

### 3) 外部微服务注册（数据库持久化）

独立部署的微服务不能直接使用宿主进程内的 `@AttachStorageInject`，应通过 core 的通用内部接口注册自己拥有的存储域：

```http
POST /api/internal/attach/storage/domain/register
Content-Type: application/json

{
  "id": "example_domain",
  "name": "示例存储域",
  "description": "由示例微服务维护的附件存储"
}
```

- `sfc-remote-client` 提供 `SfcCoreAttachStorageClient.registerDomain(domainId, name, description)` 作为统一调用入口。
- 接口只允许服务间内部调用，调用方身份取自内部调用凭证，仅用于审计；不提供对外查询、修改或注销接口。
- 定义持久化在 core 的 `attach_storage_external_domain` 表，数据库是外部定义的事实来源。外部定义在本实例未命中时按 ID 从数据库加载并缓存，因此各 core 节点不需要重启即可识别新定义，core 重启后也可恢复。
- 外部定义不可变：相同 ID 且名称、描述完全一致时重复注册是幂等的；定义不一致或占用内置存储域 ID 时返回冲突。定义注册后不支持更新或注销，文件也不会因注销而删除。
- `registerStorageDomain` 与 `@AttachStorageInject` 仍用于内置存储域，只在当前 core 进程内生效，不写入 `attach_storage_external_domain`。
- core 默认通过 JPA `ddl-auto=update` 自动建表；关闭自动建表的部署环境需由 DBA 预先创建 `attach_storage_external_domain` 表。

## 存储域复用规则

`DefaultAttachStorageManager.registerStorageDomain()` 使用 `putIfAbsent` 确保每个域只注册一次。当参数与已有注册完全相同时，重复注册会被忽略。
外部注册使用相同 ID、名称、描述重复调用也属于幂等；内置存储域与外部存储域共享同一命名空间，外部服务不得占用内置存储域 ID。
**不同存储域之间完全隔离**，每个域拥有独立的根目录。

## 已注册存储域一览

| 存储域 ID                  | 名称        | 所属模块                    | 用途         |
|-------------------------|-----------|-------------------------|------------|
| `user_avatar`           | 用户头像      | `sfc-core`              | 用户头像文件     |
| `thumbnail`             | 缩略图缓存     | `sfc-core`              | 文件缩略图缓存    |
| `third_platform_avatar` | 第三方平台头像缓存 | `sfc-core`              | 第三方登录头像缓存  |
| `breakpoint`            | 断点续传      | `sfc-core`              | 断点续传任务分片缓存 |
| `quick_share`           | 快速分享      | `sfc-ext-quick-share`   | 快速分享临时文件   |
| `pxe-boot`              | PXE启动缓存   | `sfc-ext-pxe-boot`      | ISO资源提取缓存  |
| `ve`                    | 视频元数据     | `sfc-ext-video-enhance` | 视频字幕提取缓存   |
| `ai_chat`               | AI对话附件    | `sfc-ai-service`        | AI 对话直接送入模型的附件（外部注册，持久化在数据库） |

## 注册存储域的注意事项

- 存储域 ID 只能包含字母、数字、`.`、`-` 和 `_`。
- 不能使用 `.` 或 `..` 作为存储域 ID。
- 外部注册的存储域 ID、名称、描述最大长度分别为 128、128、512 个字符。
- 同一个存储域可以被多个服务复用（当注册参数完全相同时），例如 `third_platform_avatar` 被 `ThirdPartyPlatformManagerImpl` 和
  `AbstractThirdPartyPlatformHandler` 共用。
- 存储域根目录在注册时会自动创建。

## 路径安全

`DefaultAttachStorage` 对所有文件路径进行规范化处理：

- 自动统一路径分隔符为 `/`。
- 阻止 `..` 越过存储域根目录。
- 路径为空时视为访问存储域根目录，但在文件操作（如 `saveFile`）中路径不能为空。

## 代码参考

- `@AttachStorageInject` 注解：`sfc-api/.../service/file/store/attach/AttachStorageInject.java`
- 注解处理器：`sfc-core/.../service/file/store/attach/AttachStorageInjectProcessor.java`
- 管理器接口：`sfc-api/.../service/file/store/attach/AttachStorageManager.java`
- `DefaultAttachStorageManager`：`sfc-core/.../service/file/store/attach/DefaultAttachStorageManager.java`
- `DefaultAttachStorage`：`sfc-core/.../service/file/store/attach/DefaultAttachStorage.java`
- 外部定义实体与仓库：`sfc-api/.../model/po/AttachStorageExternalDomain.java`、`sfc-api/.../dao/jpa/AttachStorageExternalDomainRepo.java`
- 内部注册接口：`sfc-core/.../controller/internal/AttachStorageInternalController.java`
- 远程客户端：`microservices/sfc-remote-client/.../client/SfcCoreAttachStorageClient.java`
