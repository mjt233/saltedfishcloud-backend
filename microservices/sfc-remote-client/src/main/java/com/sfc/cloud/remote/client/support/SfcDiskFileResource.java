package com.sfc.cloud.remote.client.support;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * sfc-core 远程文件的只读延迟资源。
 *
 * <p>{@link #getInputStream()} 每次调用都会通过 RestClient 重新发起一次流式下载，返回实时响应体流，
 * 关闭流时释放该次下载连接。元数据方法首次调用时单独发起一次取头请求并缓存响应头；失败不永久缓存。
 * 不提供本地文件、URL/URI 或相对资源语义。</p>
 */
@NullMarked
public class SfcDiskFileResource extends AbstractResource {

    /** 文件完整路径 */
    private final String path;

    /** 资源描述，仅包含标识信息而不包含凭证 */
    private final String description;

    /** 每次调用创建一次新的 RestClient 下载响应；创建 Resource 时不会调用 */
    private final Supplier<@Nullable ResponseEntity<InputStream>> responseSupplier;

    /** 保护元数据取头请求，避免并发元数据调用重复发起同一轮取头 */
    private final Object metadataLock = new Object();

    /** 首次成功取头后缓存的元数据；尚未成功时为 null */
    private volatile @Nullable Metadata metadata;

    /**
     * 创建远程文件资源，构造过程不发起网络请求。
     *
     * @param uid              资源所属用户ID，0 表示公共网盘
     * @param path             文件路径，需要包含文件名本身
     * @param responseSupplier 每次返回一个新 RestClient 下载响应的供应器
     */
    public SfcDiskFileResource(long uid, String path,
                               Supplier<@Nullable ResponseEntity<InputStream>> responseSupplier) {
        this(path, "SfcDiskFileResource[uid=" + uid + ", path='" + path + "']", responseSupplier);
    }

    /**
     * 构造远程文件资源。
     *
     * @param path             文件路径
     * @param description      资源描述
     * @param responseSupplier 每次返回一个新 RestClient 下载响应的供应器
     */
    private SfcDiskFileResource(String path, String description,
                                Supplier<@Nullable ResponseEntity<InputStream>> responseSupplier) {
        this.path = Objects.requireNonNull(path, "path 不能为 null");
        this.description = Objects.requireNonNull(description, "description 不能为 null");
        this.responseSupplier = Objects.requireNonNull(responseSupplier, "responseSupplier 不能为 null");
    }

    /**
     * 创建附属存储域内文件的延迟下载资源。
     *
     * @param domain           附属存储域标识
     * @param path             存储域内的相对文件路径
     * @param responseSupplier 每次返回一个新 RestClient 下载响应的供应器
     * @return 延迟下载的远程文件资源
     */
    public static SfcDiskFileResource forAttachStorage(
            String domain, String path, Supplier<@Nullable ResponseEntity<InputStream>> responseSupplier) {
        Objects.requireNonNull(domain, "domain 不能为 null");
        return new SfcDiskFileResource(path,
                "SfcDiskFileResource[domain='" + domain + "', path='" + path + "']", responseSupplier);
    }

    /**
     * 判断远程文件是否可用；复用元数据取头结果，失败不永久缓存。
     *
     * @return 成功取得下载响应头时为 true，否则为 false
     */
    @Override
    public boolean exists() {
        try {
            loadMetadata();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * 判断远程文件是否可读；复用元数据取头结果，失败不永久缓存。
     *
     * @return 成功取得下载响应头时为 true，否则为 false
     */
    @Override
    public boolean isReadable() {
        return exists();
    }

    /**
     * 获取最新一次远程流式下载的输入流；每次调用都会重新下载。
     *
     * @return 实时响应体输入流，关闭该流会释放本次下载连接
     * @throws IOException 发起下载、响应校验或打开正文失败时抛出
     */
    @Override
    public InputStream getInputStream() throws IOException {
        ResponseEntity<InputStream> response = openResponse();
        InputStream body = response.getBody();
        if (body == null) {
            throw new IOException("远程下载响应正文为空: " + getDescription());
        }
        return body;
    }

    /**
     * 获取文件长度；首次调用会发起取头请求并缓存响应头。
     *
     * @return 响应头中的长度；缺失或非法时为 -1
     * @throws IOException 取头请求失败时抛出
     */
    @Override
    public long contentLength() throws IOException {
        return loadMetadata().contentLength();
    }

    /**
     * 获取文件最后修改时间；首次调用会发起取头请求并缓存响应头。
     *
     * @return 毫秒时间戳；响应头缺失或非法时为 -1
     * @throws IOException 取头请求失败时抛出
     */
    @Override
    public long lastModified() throws IOException {
        return loadMetadata().lastModified();
    }

    /**
     * 获取文件名；首次调用会发起取头请求，失败时回退为路径最后一段。
     *
     * @return 响应头文件名，缺失时回退为路径最后一段
     */
    @Override
    public String getFilename() {
        try {
            return loadMetadata().filename();
        } catch (IOException e) {
            // getFilename 不能声明 IOException；失败不缓存，后续元数据调用仍可重试
            return fallbackFilename();
        }
    }

    /**
     * 获取资源描述，仅包含坐标信息而不包含凭证。
     *
     * @return 资源描述
     */
    @Override
    public String getDescription() {
        return description;
    }

    /**
     * 远程下载资源不对应本地文件。
     *
     * @return 不返回
     * @throws UnsupportedOperationException 始终抛出
     */
    @Override
    public File getFile() {
        throw new UnsupportedOperationException("远程下载资源不支持本地文件语义");
    }

    /**
     * 远程下载资源不暴露内部下载地址。
     *
     * @return 不返回
     * @throws UnsupportedOperationException 始终抛出
     */
    @Override
    public URI getURI() {
        throw new UnsupportedOperationException("远程下载资源不支持 URI 语义");
    }

    /**
     * 不支持基于相对路径创建子资源。
     *
     * @param relativePath 相对路径
     * @return 不返回
     * @throws UnsupportedOperationException 始终抛出
     */
    @Override
    public Resource createRelative(String relativePath) {
        throw new UnsupportedOperationException("远程下载资源不支持相对资源语义: " + relativePath);
    }

    /**
     * 获取缓存的元数据；未缓存时同步发起一次取头请求，失败不缓存。
     *
     * @return 成功取得的元数据
     * @throws IOException 取头请求失败时抛出
     */
    private Metadata loadMetadata() throws IOException {
        Metadata cached = metadata;
        if (cached != null) {
            return cached;
        }
        synchronized (metadataLock) {
            cached = metadata;
            if (cached != null) {
                return cached;
            }
            ResponseEntity<InputStream> response = openResponse();
            try {
                Metadata loaded = parseMetadata(response);
                metadata = loaded;
                return loaded;
            } finally {
                closeQuietly(response);
            }
        }
    }

    /**
     * 发起一次下载并校验成功状态；失败时负责关闭响应并抛出 IOException。
     *
     * @return 状态为 2xx 的下载响应
     * @throws IOException 发起下载或状态校验失败时抛出
     */
    private ResponseEntity<InputStream> openResponse() throws IOException {
        ResponseEntity<InputStream> response;
        try {
            response = responseSupplier.get();
        } catch (RuntimeException e) {
            throw remoteFailure(e);
        }
        if (response == null) {
            throw new IOException("远程下载未返回响应: " + getDescription());
        }
        int status = response.getStatusCode().value();
        if (status < 200 || status >= 300) {
            closeQuietly(response);
            throw new IOException("远程下载失败[HTTP " + status + "]: " + getDescription());
        }
        return response;
    }

    /**
     * 将运行时远程异常包装为 IOException 并保留原始 cause。
     *
     * @param cause 运行时远程异常
     * @return 包装后的 IOException
     */
    private IOException remoteFailure(RuntimeException cause) {
        String message = cause.getMessage();
        return new IOException(message == null || message.isBlank() ? "发起远程下载失败" : message, cause);
    }

    /**
     * 从成功下载响应解析并返回元数据。
     *
     * @param response 成功的下载响应
     * @return 响应头元数据
     */
    private Metadata parseMetadata(ResponseEntity<InputStream> response) {
        String filename = fallbackFilename();
        HttpHeaders headers = response.getHeaders();
        String disposition = headers.getFirst(HttpHeaders.CONTENT_DISPOSITION);
        if (StringUtils.hasText(disposition)) {
            try {
                String headerFilename = ContentDisposition.parse(disposition).getFilename();
                if (StringUtils.hasText(headerFilename)) {
                    filename = headerFilename;
                }
            } catch (IllegalArgumentException ignored) {
                // 非法响应头按缺失处理，回退路径文件名
            }
        }
        long length = parseContentLength(headers.getFirst(HttpHeaders.CONTENT_LENGTH));
        long modified = parseLastModified(headers.getFirst(HttpHeaders.LAST_MODIFIED));
        return new Metadata(filename, length, modified);
    }

    /**
     * 从路径提取文件名兜底值。
     *
     * @return 路径最后一段；路径为空时返回原路径
     */
    private String fallbackFilename() {
        String filename = StringUtils.getFilename(path);
        return StringUtils.hasText(filename) ? filename : path;
    }

    /**
     * 解析 Content-Length 响应头。
     *
     * @param value 响应头原文
     * @return 非负长度；缺失或非法时为 -1
     */
    private long parseContentLength(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return -1L;
        }
        try {
            long length = Long.parseLong(value.trim());
            return length >= 0 ? length : -1L;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    /**
     * 解析 Last-Modified 响应头。
     *
     * @param value 响应头原文
     * @return 毫秒时间戳；缺失或非法时为 -1
     */
    private long parseLastModified(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return -1L;
        }
        try {
            return ZonedDateTime.parse(value.trim(), DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli();
        } catch (DateTimeParseException e) {
            return -1L;
        }
    }

    /**
     * 静默关闭下载响应，避免释放失败覆盖主流程异常。
     *
     * @param response 要关闭的响应，正文流可为 null
     */
    private void closeQuietly(ResponseEntity<InputStream> response) {
        InputStream body = response.getBody();
        if (body != null) {
            try {
                body.close();
            } catch (IOException ignored) {
                // 关闭阶段异常不能覆盖元数据读取结果
            }
        }
    }

    /**
     * 远程文件元数据快照。
     *
     * @param filename      文件名
     * @param contentLength 文件长度，未知为 -1
     * @param lastModified  最后修改时间毫秒戳，未知为 -1
     */
    private record Metadata(String filename, long contentLength, long lastModified) {
    }

}
