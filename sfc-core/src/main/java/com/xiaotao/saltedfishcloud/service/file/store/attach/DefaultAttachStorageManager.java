package com.xiaotao.saltedfishcloud.service.file.store.attach;

import com.sfc.common.exception.SfcJsonException;
import com.sfc.common.utils.SfcStringUtils;
import com.xiaotao.saltedfishcloud.config.SysProperties;
import com.xiaotao.saltedfishcloud.dao.jpa.AttachStorageExternalDomainRepo;
import com.xiaotao.saltedfishcloud.model.po.AttachStorageExternalDomain;
import com.xiaotao.saltedfishcloud.service.file.StoreServiceFactory;
import com.xiaotao.saltedfishcloud.service.file.store.Storage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 默认的附属存储服务管理器实现。
 * <p>
 * 所有附属存储文件都会被限制在 {@code sys.store.root/attach/<storageDomainId>} 目录下，
 * 即使调用方在路径中传入 {@code .} 或 {@code ..} 也不允许越过该目录。
 * <p>
 * 存储域定义有两个来源：内置存储域由 {@code @AttachStorageInject} 在进程内注册；
 * 外部微服务注册的定义持久化在 {@code attach_storage_external_domain} 表中。
 * 外部定义在本实例内存未命中时按 ID 从数据库加载并缓存，因此各 core 节点无需重启即可识别新定义。
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class DefaultAttachStorageManager implements AttachStorageManager {
    /** 附属存储在系统存储根目录下的公共目录名。 */
    private static final String ATTACH_ROOT_DIR = "attach";

    /** 存储域标识允许使用的字符。 */
    private static final Pattern STORAGE_DOMAIN_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]+$");

    /** 外部存储域标识的最大长度。 */
    private static final int MAX_DOMAIN_ID_LENGTH = 128;

    /** 外部存储域名称的最大长度。 */
    private static final int MAX_DOMAIN_NAME_LENGTH = 128;

    /** 外部存储域描述的最大长度。 */
    private static final int MAX_DOMAIN_DESCRIPTION_LENGTH = 512;

    /** 外部存储域注册方服务名审计列的最大长度。 */
    private static final int MAX_REGISTERED_BY_LENGTH = 128;

    /** 存储域根目录所在的基础存储服务工厂。 */
    private final StoreServiceFactory storeServiceFactory;

    /** 系统属性配置。 */
    private final SysProperties sysProperties;

    /** 外部存储域定义仓库；延迟解析，避免在 BeanPostProcessor 早期初始化阶段触发 JPA 依赖链。 */
    private final ObjectProvider<AttachStorageExternalDomainRepo> externalDomainRepoProvider;

    /** 当前实例通过注解或编程方式注册的内置存储域。 */
    private final Map<String, AttachStorageDomainDefinition> localDefinitionMap = new ConcurrentHashMap<>();

    /** 当前实例已从数据库加载的外部存储域定义缓存。 */
    private final Map<String, AttachStorageDomainDefinition> externalDefinitionMap = new ConcurrentHashMap<>();

    /** 已创建的附属存储实例缓存。 */
    private final Map<String, AttachStorage> storageMap = new ConcurrentHashMap<>();

    /** 同一实例内串行化外部注册，配合数据库主键约束处理跨节点并发注册。 */
    private final Object externalRegistrationLock = new Object();

    /**
     * {@inheritDoc}
     */
    @Override
    public AttachStorage getStorage(String storageDomainId) {
        String normalizedStorageDomainId = normalizeStorageDomainId(storageDomainId);
        if (resolveDefinition(normalizedStorageDomainId) == null) {
            throw new SfcJsonException(404, "附属存储域不存在：" + normalizedStorageDomainId);
        }
        return storageMap.computeIfAbsent(
                normalizedStorageDomainId,
                id -> new DefaultAttachStorage(storeServiceFactory,
                        SfcStringUtils.appendPath(getAttachRootPath(), id))
        );
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void registerStorageDomain(AttachStorageDomainDefinition definition) {
        if (definition == null) {
            throw new SfcJsonException(400, "附属存储域定义不能为空");
        }
        AttachStorageDomainDefinition copiedDefinition = copyDefinition(definition);
        String normalizedStorageDomainId = normalizeStorageDomainId(copiedDefinition.getId());
        copiedDefinition.setId(normalizedStorageDomainId);
        if (externalDefinitionMap.containsKey(normalizedStorageDomainId)) {
            throw new SfcJsonException(409, "存储域 ID 已被外部注册占用：" + normalizedStorageDomainId);
        }
        AttachStorageDomainDefinition exists = localDefinitionMap.putIfAbsent(normalizedStorageDomainId, copiedDefinition);
        if (exists != null) {
            // 不同服务可能会复用一个存储域，当存储域配置相同时允许重复注册
            if (exists.equals(copiedDefinition)) {
                return;
            }
            throw new SfcJsonException(400, "附属存储域已注册：" + normalizedStorageDomainId);
        }
        try {
            getStorageProvider().mkdirs(getStorageDomainRootPath(normalizedStorageDomainId));
            log.info("[Attach Storage]注册附属存储域：{}", normalizedStorageDomainId);
        } catch (IOException e) {
            localDefinitionMap.remove(normalizedStorageDomainId, copiedDefinition);
            storageMap.remove(normalizedStorageDomainId);
            throw createInitializationException(normalizedStorageDomainId, e);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AttachStorageDomainDefinition registerExternalStorageDomain(AttachStorageDomainDefinition definition,
                                                                       String registeredBy) {
        AttachStorageDomainDefinition normalizedDefinition = normalizeExternalDefinition(definition);
        String storageDomainId = normalizedDefinition.getId();
        synchronized (externalRegistrationLock) {
            if (localDefinitionMap.containsKey(storageDomainId)) {
                throw new SfcJsonException(409, "存储域 ID 已被内置存储域占用：" + storageDomainId);
            }
            AttachStorageExternalDomainRepo repo = requireExternalDomainRepo();
            Optional<AttachStorageExternalDomain> existing = repo.findById(storageDomainId);
            if (existing.isPresent()) {
                return reactivateExternalDefinition(existing.get(), normalizedDefinition);
            }
            AttachStorageExternalDomain entity = new AttachStorageExternalDomain();
            entity.setDomainId(storageDomainId);
            entity.setName(normalizedDefinition.getName());
            entity.setDescription(normalizedDefinition.getDescription());
            entity.setRegisteredBy(normalizeRegisteredBy(registeredBy));
            entity.setCreateAt(new Date());
            try {
                repo.saveAndFlush(entity);
            } catch (DataIntegrityViolationException e) {
                // 另一个 core 节点可能已并发写入同一 ID；唯一主键兜底后按已存在定义重新判定幂等性。
                AttachStorageExternalDomain concurrent = repo.findById(storageDomainId).orElse(null);
                if (concurrent == null) {
                    throw e;
                }
                return reactivateExternalDefinition(concurrent, normalizedDefinition);
            }
            activateExternalDefinition(normalizedDefinition);
            log.info("[Attach Storage]外部服务注册附属存储域：{}，调用方：{}", storageDomainId, registeredBy);
            return normalizedDefinition;
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void removeStorageDomain(String storageDomainId) {
        String normalizedStorageDomainId = normalizeStorageDomainId(storageDomainId);
        localDefinitionMap.remove(normalizedStorageDomainId);
        externalDefinitionMap.remove(normalizedStorageDomainId);
        storageMap.remove(normalizedStorageDomainId);
        log.info("[Attach Storage]移除附属存储域：{}", normalizedStorageDomainId);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<AttachStorageDomainDefinition> listStorageDomain() {
        Map<String, AttachStorageDomainDefinition> definitions = new HashMap<>(localDefinitionMap);
        AttachStorageExternalDomainRepo repo = externalDomainRepoProvider.getIfAvailable();
        if (repo != null) {
            for (AttachStorageExternalDomain entity : repo.findAll()) {
                definitions.putIfAbsent(entity.getDomainId(), toDefinition(entity));
            }
        }
        return definitions.values()
                .stream()
                .map(this::copyDefinition)
                .sorted(Comparator.comparing(AttachStorageDomainDefinition::getId))
                .toList();
    }

    /**
     * 解析存储域定义：先查内置内存注册表，再查外部定义缓存，最后按 ID 从数据库加载外部定义。
     *
     * @param storageDomainId 已规范化的存储域标识
     * @return 存储域定义；不存在时返回 null
     */
    private AttachStorageDomainDefinition resolveDefinition(String storageDomainId) {
        AttachStorageDomainDefinition localDefinition = localDefinitionMap.get(storageDomainId);
        if (localDefinition != null) {
            return localDefinition;
        }
        AttachStorageDomainDefinition externalDefinition = externalDefinitionMap.get(storageDomainId);
        if (externalDefinition != null) {
            return externalDefinition;
        }
        AttachStorageExternalDomainRepo repo = externalDomainRepoProvider.getIfAvailable();
        if (repo == null) {
            return null;
        }
        Optional<AttachStorageExternalDomain> entity = repo.findById(storageDomainId);
        if (entity.isEmpty()) {
            return null;
        }
        AttachStorageDomainDefinition loadedDefinition = toDefinition(entity.get());
        activateExternalDefinition(loadedDefinition);
        return loadedDefinition;
    }

    /**
     * 校验已存在的外部定义与本次注册定义一致后，激活本实例缓存并确保目录存在。
     *
     * @param entity              已存在的外部定义实体
     * @param normalizedDefinition 本次请求规范化后的定义
     * @return 已存在的规范化定义
     */
    private AttachStorageDomainDefinition reactivateExternalDefinition(AttachStorageExternalDomain entity,
                                                                       AttachStorageDomainDefinition normalizedDefinition) {
        AttachStorageDomainDefinition existingDefinition = toDefinition(entity);
        if (!existingDefinition.equals(normalizedDefinition)) {
            throw new SfcJsonException(409, "外部附属存储域已注册且定义不一致：" + normalizedDefinition.getId());
        }
        activateExternalDefinition(existingDefinition);
        return existingDefinition;
    }

    /**
     * 激活外部定义：确保其存储目录存在并写入本实例缓存。
     *
     * @param definition 已规范化的外部存储域定义
     */
    private void activateExternalDefinition(AttachStorageDomainDefinition definition) {
        try {
            getStorageProvider().mkdirs(getStorageDomainRootPath(definition.getId()));
        } catch (IOException e) {
            throw createInitializationException(definition.getId(), e);
        }
        externalDefinitionMap.put(definition.getId(), definition);
    }

    /**
     * 规范化并校验外部服务提交的存储域定义，同时限制写入数据库字段的长度。
     *
     * @param definition 原始定义
     * @return 规范化后的定义
     */
    private AttachStorageDomainDefinition normalizeExternalDefinition(AttachStorageDomainDefinition definition) {
        if (definition == null) {
            throw new SfcJsonException(400, "附属存储域定义不能为空");
        }
        String id = normalizeStorageDomainId(definition.getId());
        if (id.length() > MAX_DOMAIN_ID_LENGTH) {
            throw new SfcJsonException(400, "附属存储域ID长度不能超过 " + MAX_DOMAIN_ID_LENGTH);
        }
        String name = definition.getName();
        name = SfcStringUtils.hasText(name) ? name.trim() : id;
        if (name.length() > MAX_DOMAIN_NAME_LENGTH) {
            throw new SfcJsonException(400, "附属存储域名称长度不能超过 " + MAX_DOMAIN_NAME_LENGTH);
        }
        String description = definition.getDescription() == null ? "" : definition.getDescription().trim();
        if (description.length() > MAX_DOMAIN_DESCRIPTION_LENGTH) {
            throw new SfcJsonException(400, "附属存储域描述长度不能超过 " + MAX_DOMAIN_DESCRIPTION_LENGTH);
        }
        return AttachStorageDomainDefinition.builder()
                .id(id)
                .name(name)
                .description(description)
                .build();
    }

    /**
     * 规范化仅用于审计的调用方服务名，避免超出数据库列长度导致注册失败。
     *
     * @param registeredBy 内部调用凭证中的调用方服务名
     * @return 可直接写入审计列的服务名
     */
    private String normalizeRegisteredBy(String registeredBy) {
        if (!SfcStringUtils.hasText(registeredBy)) {
            return null;
        }
        String normalized = registeredBy.trim();
        return normalized.length() > MAX_REGISTERED_BY_LENGTH
                ? normalized.substring(0, MAX_REGISTERED_BY_LENGTH) : normalized;
    }

    /**
     * 获取外部存储域定义仓库。
     *
     * @return 外部存储域定义仓库
     */
    private AttachStorageExternalDomainRepo requireExternalDomainRepo() {
        AttachStorageExternalDomainRepo repo = externalDomainRepoProvider.getIfAvailable();
        if (repo == null) {
            throw new SfcJsonException(500, "外部附属存储域仓库未就绪");
        }
        return repo;
    }

    /**
     * 将外部存储域实体转换为领域定义。
     *
     * @param entity 外部存储域实体
     * @return 存储域定义
     */
    private AttachStorageDomainDefinition toDefinition(AttachStorageExternalDomain entity) {
        return AttachStorageDomainDefinition.builder()
                .id(entity.getDomainId())
                .name(entity.getName())
                .description(entity.getDescription())
                .build();
    }

    /**
     * 创建附属存储目录初始化失败异常。
     *
     * @param storageDomainId 存储域标识
     * @param cause           目录初始化异常
     * @return 带业务消息和原始原因的异常
     */
    private SfcJsonException createInitializationException(String storageDomainId, IOException cause) {
        log.error("[Attach Storage]初始化附属存储域失败：{}", storageDomainId, cause);
        SfcJsonException exception = new SfcJsonException("初始化附属存储域失败：" + storageDomainId + "，" + cause.getMessage());
        exception.initCause(cause);
        return exception;
    }

    /**
     * 获取当前生效的底层原始存储操作器。
     */
    private Storage getStorageProvider() {
        return storeServiceFactory.getService().getStorageProvider();
    }

    /**
     * 获取附属存储的公共根目录。
     */
    private String getAttachRootPath() {
        return SfcStringUtils.appendPath(sysProperties.getStore().getRoot(), ATTACH_ROOT_DIR);
    }

    /**
     * 获取指定存储域的根目录。
     */
    private String getStorageDomainRootPath(String storageDomainId) {
        return SfcStringUtils.appendPath(getAttachRootPath(), normalizeStorageDomainId(storageDomainId));
    }

    /**
     * 复制一份存储域定义，避免外部修改内部状态。
     */
    private AttachStorageDomainDefinition copyDefinition(AttachStorageDomainDefinition definition) {
        AttachStorageDomainDefinition copied = new AttachStorageDomainDefinition();
        copied.setId(definition.getId());
        copied.setName(definition.getName());
        copied.setDescription(definition.getDescription());
        return copied;
    }

    /**
     * 规范化并校验存储域标识。
     */
    private String normalizeStorageDomainId(String storageDomainId) {
        if (storageDomainId == null) {
            throw new SfcJsonException(400, "附属存储域ID不能为空");
        }
        String normalizedStorageDomainId = storageDomainId.trim();
        if (normalizedStorageDomainId.isEmpty()) {
            throw new SfcJsonException(400, "附属存储域ID不能为空");
        }
        if (!STORAGE_DOMAIN_ID_PATTERN.matcher(normalizedStorageDomainId).matches()) {
            throw new SfcJsonException(400, "附属存储域ID包含非法字符：" + storageDomainId);
        }
        if (".".equals(normalizedStorageDomainId) || "..".equals(normalizedStorageDomainId)) {
            throw new SfcJsonException(400, "附属存储域ID不合法：" + storageDomainId);
        }
        return normalizedStorageDomainId;
    }

}
