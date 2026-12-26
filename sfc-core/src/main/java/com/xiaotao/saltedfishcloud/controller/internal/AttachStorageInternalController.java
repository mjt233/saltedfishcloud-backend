package com.xiaotao.saltedfishcloud.controller.internal;

import com.sfc.cloud.auth.SfcInternalAuthConstants;
import com.sfc.cloud.auth.SfcInternalTokenVerificationResult;
import com.sfc.cloud.model.SfcAttachStorageDomain;
import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.model.json.SfcJsonResult;
import com.xiaotao.saltedfishcloud.annotations.AllowAnonymous;
import com.xiaotao.saltedfishcloud.annotations.NotBlock;
import com.xiaotao.saltedfishcloud.annotations.ProtectBlock;
import com.xiaotao.saltedfishcloud.enums.ProtectLevel;
import com.xiaotao.saltedfishcloud.service.file.store.attach.AttachStorage;
import com.xiaotao.saltedfishcloud.service.file.store.attach.AttachStorageDomainDefinition;
import com.xiaotao.saltedfishcloud.service.file.store.attach.AttachStorageManager;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * 附属存储（AttachStorage）微服务间内部接口。
 *
 * <p>该控制器负责外部存储域注册以及存储域内的原始文件操作；业务归属、路径规划和授权由调用方管理。
 * {@code /api/internal/**} 前缀由内部鉴权过滤器强制校验服务间调用凭证，客户端无法直接访问。</p>
 */
@RestController
@RequestMapping(AttachStorageInternalController.PREFIX)
@ProtectBlock
@RequiredArgsConstructor
@Tag(name = "附属存储-sfc-core微服务间内部接口")
public class AttachStorageInternalController {

    /** 接口前缀。 */
    public static final String PREFIX = "/api/internal/attach/storage";

    /** 附属存储域管理器。 */
    private final AttachStorageManager attachStorageManager;

    /**
     * 注册由外部微服务声明并持久化的附属存储域定义。
     *
     * <p>注册只允许新增或幂等重放，不支持修改或注销。调用方服务名取自内部调用凭证，仅用于审计。
     * 定义不合法或与内置存储域、既有外部定义冲突时拒绝注册。</p>
     *
     * @param domain             待注册的存储域定义
     * @param httpServletRequest 当前请求，用于读取内部调用凭证校验结果
     * @return 实际生效的存储域定义
     */
    @PostMapping("domain/register")
    @AllowAnonymous
    public SfcJsonResult<SfcAttachStorageDomain> registerDomain(@RequestBody SfcAttachStorageDomain domain,
                                                                HttpServletRequest httpServletRequest) {
        if (domain == null) {
            throw new SfcJsonException(400, "附属存储域定义不能为空");
        }
        AttachStorageDomainDefinition definition = AttachStorageDomainDefinition.builder()
                .id(domain.getId())
                .name(domain.getName())
                .description(domain.getDescription())
                .build();
        AttachStorageDomainDefinition registered = attachStorageManager.registerExternalStorageDomain(
                definition, resolveCallerService(httpServletRequest));
        return SfcJsonResult.getInstance(SfcAttachStorageDomain.builder()
                .id(registered.getId())
                .name(registered.getName())
                .description(registered.getDescription())
                .build());
    }

    /**
     * 将文件上传到指定附属存储域。
     *
     * @param domain 附属存储域标识
     * @param path   存储域内的相对文件路径
     * @param file   待保存的文件
     * @return 保存后的文件字节数
     * @throws IOException 写入附属存储失败时抛出
     */
    @PostMapping("upload")
    @AllowAnonymous
    public SfcJsonResult<Long> upload(@RequestParam("domain") String domain,
                                      @RequestParam("path") String path,
                                      @RequestPart("file") MultipartFile file) throws IOException {
        if (file == null) {
            throw new SfcJsonException(400, "上传文件不能为空");
        }
        return SfcJsonResult.getInstance(getStorage(domain).saveFile(path, file.getResource()));
    }

    /**
     * 下载附属存储域内的文件。
     *
     * @param domain 附属存储域标识
     * @param path   存储域内的相对文件路径
     * @return 文件资源响应
     * @throws IOException 读取附属存储失败时抛出
     */
    @GetMapping("download")
    @AllowAnonymous
    @NotBlock(level = ProtectLevel.DATA_CHECKING)
    public ResponseEntity<Resource> download(@RequestParam("domain") String domain,
                                             @RequestParam("path") String path) throws IOException {
        Optional<Resource> file = getStorage(domain).getFile(path);
        if (file.isEmpty() || !file.get().exists()) {
            throw new SfcJsonException(404, "附属存储文件不存在");
        }
        Resource resource = file.get();
        long length = resource.contentLength();
        String fileName = path.substring(path.lastIndexOf('/') + 1);
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().filename(fileName, StandardCharsets.UTF_8).build().toString());
        if (length >= 0) {
            builder.contentLength(length);
        }
        return builder.body(resource);
    }

    /**
     * 判断附属存储域内指定路径是否存在。
     *
     * @param domain 附属存储域标识
     * @param path   存储域内的相对路径
     * @return 路径存在时为 true
     * @throws IOException 访问附属存储失败时抛出
     */
    @GetMapping("exists")
    @AllowAnonymous
    public SfcJsonResult<Boolean> exists(@RequestParam("domain") String domain,
                                         @RequestParam("path") String path) throws IOException {
        return SfcJsonResult.getInstance(getStorage(domain).exist(path));
    }

    /**
     * 删除附属存储域内的文件或目录。
     *
     * @param domain 附属存储域标识
     * @param path   存储域内的相对路径
     * @return 空成功响应
     * @throws IOException 删除失败时抛出
     */
    @PostMapping("delete")
    @AllowAnonymous
    public SfcJsonResult<Object> delete(@RequestParam("domain") String domain,
                                        @RequestParam("path") String path) throws IOException {
        getStorage(domain).delete(path);
        return SfcJsonResult.emptySuccess();
    }

    /**
     * 获取指定附属存储域。
     *
     * @param domain 附属存储域标识
     * @return 附属存储实例
     */
    private AttachStorage getStorage(String domain) {
        return attachStorageManager.getStorage(domain);
    }

    /**
     * 从内部调用鉴权结果中读取调用方服务名。
     *
     * @param httpServletRequest 当前内部调用请求
     * @return 调用方服务名；无校验结果时为 null
     */
    private String resolveCallerService(HttpServletRequest httpServletRequest) {
        Object attribute = httpServletRequest.getAttribute(SfcInternalAuthConstants.Attr.TOKEN_VERIFICATION_RESULT);
        if (attribute instanceof SfcInternalTokenVerificationResult verification && verification.valid()) {
            return verification.issuer();
        }
        return null;
    }
}
