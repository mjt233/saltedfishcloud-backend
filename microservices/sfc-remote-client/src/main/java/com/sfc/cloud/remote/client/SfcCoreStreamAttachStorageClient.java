package com.sfc.cloud.remote.client;

import com.sfc.cloud.exception.SfcRemoteApiException;
import com.sfc.common.model.json.SfcJsonResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * sfc-core 附属存储的流式上传客户端。
 */
@Slf4j
class SfcCoreStreamAttachStorageClient {

    /** 上传接口路径。 */
    private static final String UPLOAD_PATH = SfcCoreAttachStorageFeignClient.PREFIX + "/upload";

    /** 文件部件名。 */
    private static final String PART_FILE = "file";

    /** 无法得知文件名时的兜底名称。 */
    private static final String DEFAULT_FILE_NAME = "upload.bin";

    /** 异常消息中的方法标识。 */
    private static final String METHOD_KEY = "SfcCoreStreamAttachStorageClient#upload";

    /** 流式 RestClient。 */
    private final RestClient restClient;

    /**
     * 构造流式上传客户端。
     *
     * @param restClient 已装配目标地址与凭证透传的 RestClient
     */
    SfcCoreStreamAttachStorageClient(RestClient restClient) {
        this.restClient = Objects.requireNonNull(restClient, "restClient 不能为 null");
    }

    /**
     * 将资源上传到 core 指定附属存储域。
     *
     * @param domain   附属存储域标识
     * @param path     存储域内的相对文件路径
     * @param file     待保存资源
     * @param fileName 上传部件的文件名；为空时使用资源文件名
     * @return core 返回的保存字节数信封
     */
    SfcJsonResult<Long> upload(String domain, String path, Resource file, String fileName) {
        Objects.requireNonNull(file, "file 不能为 null");
        Objects.requireNonNull(path, "path 不能为 null");
        String resolvedFileName = resolveFileName(file, fileName);
        MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>(3);
        parts.add(PART_FILE, new HttpEntity<>(file, filePartHeaders(resolvedFileName)));
        parts.add("domain", domain);
        parts.add("path", path);

        long start = System.currentTimeMillis();
        SfcJsonResult<Long> result = restClient.post()
                .uri(UPLOAD_PATH)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(parts)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {
                });
        if (result == null) {
            throw new SfcRemoteApiException(200, 500, 200, METHOD_KEY, "core 附属存储上传接口返回空响应体");
        }
        log.debug("[sfc-remote] 附属存储上传完成：domain={}, path={}, name={}, cost={}ms",
                domain, path, resolvedFileName, System.currentTimeMillis() - start);
        return result;
    }

    /**
     * 解析文件部件写入的文件名。
     *
     * @param file     文件资源
     * @param fileName 显式文件名
     * @return 非空文件名
     */
    private String resolveFileName(Resource file, String fileName) {
        if (StringUtils.hasText(fileName)) {
            return fileName;
        }
        String resourceName = file.getFilename();
        return StringUtils.hasText(resourceName) ? resourceName : DEFAULT_FILE_NAME;
    }

    /**
     * 构建文件部件的请求头。
     *
     * @param fileName 文件名
     * @return 请求头
     */
    private HttpHeaders filePartHeaders(String fileName) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentDisposition(ContentDisposition.formData()
                .name(PART_FILE)
                .filename(fileName, StandardCharsets.UTF_8)
                .build());
        headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        return headers;
    }
}
