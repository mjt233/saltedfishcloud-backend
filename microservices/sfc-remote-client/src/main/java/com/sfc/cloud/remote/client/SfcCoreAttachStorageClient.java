package com.sfc.cloud.remote.client;

import com.sfc.cloud.model.SfcAttachStorageDomain;
import com.sfc.common.model.json.SfcJsonResult;
import feign.Response;
import org.springframework.core.io.Resource;

import java.util.Objects;

/**
 * sfc-core 附属存储（AttachStorage）统一远程客户端。
 *
 * <p>提供存储域注册以及指定存储域内文件的上传、下载、存在判断与删除能力；不会向调用方暴露底层存储配置。
 * 业务归属、路径生成与访问控制由使用方维护。</p>
 */
public class SfcCoreAttachStorageClient {

    /** Feign 链路：下载、存在判断与删除。 */
    private final SfcCoreAttachStorageFeignClient feignClient;

    /** 流式上传链路。 */
    private final SfcCoreStreamAttachStorageClient streamClient;

    /**
     * 构造统一客户端。
     *
     * @param feignClient  Feign 链路实现
     * @param streamClient 流式上传实现
     */
    SfcCoreAttachStorageClient(SfcCoreAttachStorageFeignClient feignClient,
                               SfcCoreStreamAttachStorageClient streamClient) {
        this.feignClient = Objects.requireNonNull(feignClient, "feignClient 不能为 null");
        this.streamClient = Objects.requireNonNull(streamClient, "streamClient 不能为 null");
    }

    /**
     * 注册本服务拥有的附属存储域定义。
     *
     * <p>相同 ID 且名称、描述完全一致时重复调用是幂等的；定义不一致或与内置存储域冲突时 core 拒绝注册。
     * 注册接口不需要用户登录态，调用方身份由服务间内部调用凭证确认。</p>
     *
     * @param domainId    存储域标识
     * @param name        存储域显示名称；为空时使用存储域标识
     * @param description 存储域描述
     * @return core 返回的实际生效定义信封
     */
    public SfcJsonResult<SfcAttachStorageDomain> registerDomain(String domainId, String name, String description) {
        return feignClient.registerDomain(SfcAttachStorageDomain.builder()
                .id(domainId)
                .name(name)
                .description(description)
                .build());
    }

    /**
     * 上传文件到指定附属存储域。
     *
     * @param domain   附属存储域标识
     * @param path     存储域内的相对文件路径
     * @param file     文件资源
     * @param fileName 文件部件名称；为空时使用资源文件名
     * @return core 返回的保存字节数信封
     */
    public SfcJsonResult<Long> upload(String domain, String path, Resource file, String fileName) {
        return streamClient.upload(domain, path, file, fileName);
    }

    /**
     * 下载附属存储域内的文件。
     *
     * @param domain 附属存储域标识
     * @param path   存储域内的相对文件路径
     * @return 原始下载响应，调用方负责关闭响应体
     */
    public Response download(String domain, String path) {
        return feignClient.download(domain, path);
    }

    /**
     * 判断附属存储域内指定路径是否存在。
     *
     * @param domain 附属存储域标识
     * @param path   存储域内的相对路径
     * @return 存在性结果信封
     */
    public SfcJsonResult<Boolean> exists(String domain, String path) {
        return feignClient.exists(domain, path);
    }

    /**
     * 删除附属存储域内的文件或目录。
     *
     * @param domain 附属存储域标识
     * @param path   存储域内的相对路径
     * @return 空成功响应信封
     */
    public SfcJsonResult<Void> delete(String domain, String path) {
        return feignClient.delete(domain, path);
    }
}
