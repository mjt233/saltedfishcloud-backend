# sfc-remote-client —— 微服务回调 sfc-core 的远程客户端 SDK

> 把 core 的网盘文件操作变成微服务里的普通方法调用，**网盘文件入口是 `SfcCoreFileClient` 一个 bean**：
> **获取列表 / 搜索 / 下载 / 上传 / 重命名 / 复制 / 移动 / 删除**。
>
> 附属存储（AttachStorage）使用独立的 `SfcCoreAttachStorageClient` bean：支持注册外部存储域，以及存储域内的上传、下载、存在判断与删除。
> 本模块是**库**（不是可运行进程）：不继承 root `pom.xml`、零宿主依赖、不产出可执行 jar。

---

---

## 快速上手

```xml

<dependency>
    <groupId>com.sfc.cloud</groupId>
    <artifactId>sfc-remote-client</artifactId>
    <version>1.0.0</version>
</dependency>
```

自动装配已就绪（`META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`），
消费方**不需要**自己写 `@EnableFeignClients`：

```java

@Service
@RequiredArgsConstructor
public class MyDiskService {
    /** 唯一入口：列表 / 搜索 / 下载 / 上传 / 重命名 / 复制 / 移动 / 删除都是同一个 bean */
    private final SfcCoreFileClient fileClient;

    /** 列出 uid=7 的 /docs 目录 */
    public List<SfcFileInfo> list() {
        return fileClient.list(7, "/docs").getDataOrThrow();
    }

    /** 在 uid=7 的网盘内全盘搜索文件名含"报表"的内容（page 从 0 开始，size 上限 100） */
    public SfcPageInfo<SfcFileInfo> search() {
        return fileClient.search(7, "报表", 0, 10).getDataOrThrow();
    }

    /** 上传本地文件（流式：边读边发，不整体进内存） */
    public Long upload(Path file) {
        return fileClient.upload(new FileSystemResource(file), 7, "/docs", null, null).getDataOrThrow();
    }

    /** 上传内存字节：ByteArrayResource 自身没有文件名，必须显式传 name */
    public Long uploadBytes(byte[] content) {
        return fileClient.upload(new ByteArrayResource(content), 7, "/docs", "hello.txt", null).getDataOrThrow();
    }

    /** 复制到同用户目录；跨用户时把两个 uid 传成不同值 */
    public void copy() {
        fileClient.copy(7, 7, 7, "/src", "/dst", true, List.of("a.txt", "b.txt")).requireSuccess();
    }

    /** 移动（剪切/粘贴）：从公共网盘移到自己的网盘 */
    public void move() {
        fileClient.move(7, 0, 7, "/pub", "/mine", false, List.of("p.txt")).requireSuccess();
    }

    /** 重命名与删除 */
    public void others() {
        fileClient.rename(7, "/docs", "old.txt", "new.txt").requireSuccess();
        fileClient.delete(7, "/docs", List.of("x.txt")).requireSuccess();
    }

    /** 下载（返回延迟资源，每次 getInputStream 都重新下载；关闭流会释放该次响应） */
    public byte[] download() throws IOException {
        try (InputStream in = fileClient.download(7, "/docs/a.txt").getInputStream()) {
            return in.readAllBytes();
        }
    }
}
```

### 远程文件资源

`download(uid, path)` 返回 `SfcDiskFileResource`，调用本身不发网络请求：

- **读取**：每次 `getInputStream()` 都通过 RestClient 重新发起流式下载并返回实时响应体流；关闭返回流会释放该次下载连接，正文不会在客户端整体缓冲。
- **身份**：`download()` 调用时按现有透传规则捕获一次用户 `Token`/uid（入站 `Token` 头→非 multipart 查询参数→`token` Cookie、`X-Sfc-Uid`；无入站请求时可由线程绑定 uid 补充 uid）；捕获到的非空值在后续每次下载请求中显式写入并覆盖自动透传的同名请求头。服务间内部凭证仍逐请求签发。未捕获的请求头不在下载链路额外做空身份抑制，由现有 RestClient 初始化器按读取时上下文处理。
- **元数据**：首次访问 `getFilename()`、`contentLength()`、`lastModified()`、`exists()` 或 `isReadable()` 时会单独发起一次取头请求并缓存响应头，不返回正文；文件名优先 `Content-Disposition`，否则回退路径最后一段，长度/修改时间未知为 `-1`。取头失败不永久缓存：`getFilename()` 回退路径名，`contentLength()` / `lastModified()` 抛 `IOException`，`exists()` / `isReadable()` 返回 `false`，后续可重试。
- **失败**：非 2xx、连接错误、空正文统一抛 `IOException`；RestClient 错误处理器抛出的原始 `SfcRemoteApiException` 或 Spring HTTP 客户端异常保留为 cause，读取流阶段的 I/O 错误直接为 `IOException`。
- **不支持**：本地文件、URL/URI 与相对资源语义。

`SfcCoreAttachStorageClient#download(domain, path)` 同样返回延迟下载的 `Resource`（实现为带有 `domain`/`path` 坐标的 `SfcDiskFileResource`）；其流式读取、身份捕获、元数据缓存与异常语义与上述一致。

---

## 配置项

| 配置键                                 | 默认值    | 说明                                                            |
|-------------------------------------|--------|---------------------------------------------------------------|
| `sfc.remote.client.connect-timeout` | `5s`   | 流式上传/下载的 JDK HttpClient 连接超时                                     |
| `sfc.remote.client.read-timeout`    | `30m`  | 流式上传/下载的读取超时；`0` 表示不限制                                           |

列表等 Feign 请求的超时、重试、日志级别沿用 Spring Cloud OpenFeign 标准配置，例如
`spring.cloud.openfeign.client.config.sfc-core.read-timeout=60000`。

> ⚠️ 服务发现寻址要求消费方注册到**同一个** Nacos（`group=SFC`、`namespace=public`）

---

## 身份与凭证

| 项          | 做法                                                                                                                         |
|------------|----------------------------------------------------------------------------------------------------------------------------|
| 身份来源       | 网关本地验签后注入 `X-Sfc-Uid`，并把用户凭证原值透传给微服务                                                                                       |
| 本 SDK      | Feign/RestClient 凭证透传组件按当前入站请求透传 `Token`（请求头 → 查询参数 → `token` Cookie）与 `X-Sfc-Uid`；`download()` 在调用时捕获一次并在后续读取中显式复用捕获到的非空值；**不产生、不解析、不校验**任何凭证 |
| 不打印        | 凭证是敏感数据：日志只记录「是否携带」，不记录其值                                                                                                  |
| 无 HTTP 上下文 | 定时任务/消息消费等线程**不伪造身份**，回调以匿名发起，需要登录的操作会被 core 拒绝（403）                                                                       |

> 🔒 框架期为「信任模式」：微服务与内部接口**只允许内网/本机暴露**，对外入口只有 `sfc-gateway`。

---

## 错误语义

core 的业务错误**同时**写进 HTTP 状态码与响应信封，因此是「双层」契约：

| 场景                              | 行为                                                                                                 |
|---------------------------------|----------------------------------------------------------------------------------------------------|
| HTTP 非 2xx（400/403/404/422/500） | 结果型接口由 `SfcRemoteErrorDecoder` 解析信封后抛 `SfcRemoteApiException`（带 `httpStatus`/`code`/`businessCode`/`msg`）；`download` 在读取流时抛 `IOException`，其 cause 为该异常 |
| HTTP 2xx 但信封 `code != 200`      | `requireSuccess()` / `getDataOrThrow()` 抛同一异常                                                      |
| 无凭证或凭证失效                        | core 固定返回 **403 + 信封**；`SfcRemoteApiException#isForbidden()` 可直接判断                                 |
| 响应体不是 core 信封                   | Feign 结果接口落到默认解码器（`FeignException`），RestClient 下载落到 Spring HTTP 客户端异常，均不吞原始响应体                                                           |

---

## 注意

- **不要**给流式上传用的 `RestClient` 装配 `@LoadBalanced` 或任何 `ClientHttpRequestInterceptor`：带拦截器的
  `DefaultRestClient` 会改用整体缓冲请求体的实现（大文件上传 OOM）。寻址交给 `SfcLoadBalancedClientHttpRequestFactory`。
