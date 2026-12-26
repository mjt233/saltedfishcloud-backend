package com.sfc.cloud.remote.client;

import com.sfc.cloud.constants.SfcServiceName;
import com.sfc.cloud.model.SfcAttachStorageDomain;
import com.sfc.common.model.json.SfcJsonResult;
import feign.Response;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * sfc-core 附属存储（AttachStorage）微服务内部接口客户端。
 *
 * <p>请求由 sfc-remote-client 自动装配的服务间凭证拦截器签发内部调用凭证；
 * 文件归属与业务路径授权由调用方负责。</p>
 */
@FeignClient(
        name = SfcServiceName.CORE,
        contextId = "sfcCoreAttachStorageClient",
        path = SfcCoreAttachStorageFeignClient.PREFIX
)
public interface SfcCoreAttachStorageFeignClient {

    /** 接口前缀。 */
    String PREFIX = "/api/internal/attach/storage";

    /**
     * 注册外部服务拥有的附属存储域定义。
     *
     * @param domain 存储域定义
     * @return 实际生效的存储域定义信封
     */
    @PostMapping("domain/register")
    SfcJsonResult<SfcAttachStorageDomain> registerDomain(@RequestBody SfcAttachStorageDomain domain);

    /**
     * 下载附属存储域内的文件。
     *
     * @param domain 附属存储域标识
     * @param path   存储域内的相对文件路径
     * @return 原始下载响应，调用方负责消费并关闭响应体
     */
    @GetMapping("download")
    Response download(@RequestParam("domain") String domain,
                      @RequestParam("path") String path);

    /**
     * 判断附属存储域内指定路径是否存在。
     *
     * @param domain 附属存储域标识
     * @param path   存储域内的相对路径
     * @return 存在性结果信封
     */
    @GetMapping("exists")
    SfcJsonResult<Boolean> exists(@RequestParam("domain") String domain,
                                  @RequestParam("path") String path);

    /**
     * 删除附属存储域内的文件或目录。
     *
     * @param domain 附属存储域标识
     * @param path   存储域内的相对路径
     * @return 空成功响应信封
     */
    @PostMapping("delete")
    SfcJsonResult<Void> delete(@RequestParam("domain") String domain,
                               @RequestParam("path") String path);
}
