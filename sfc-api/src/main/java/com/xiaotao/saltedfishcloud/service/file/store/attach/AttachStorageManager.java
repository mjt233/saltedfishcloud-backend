package com.xiaotao.saltedfishcloud.service.file.store.attach;

import java.util.List;

/**
 * 附属数据存储服务管理器
 */
public interface AttachStorageManager {

    /**
     * 获取附属存储
     * @param storageDomainId   存储域id
     */
    AttachStorage getStorage(String storageDomainId);

    /**
     * 注册存储域
     * @param definition    存储域定义
     */
    void registerStorageDomain(AttachStorageDomainDefinition definition);

    /**
     * 注册由外部微服务声明且需要持久化的存储域。
     *
     * <p>外部存储域定义一经写入数据库不可修改或删除。重复注册相同 ID 且名称、描述完全一致的定义是幂等的；
     * 定义不一致或与内置存储域冲突时拒绝注册。注册成功后，本实例及其他 core 实例均可按需使用该存储域。</p>
     *
     * @param definition   外部存储域定义
     * @param registeredBy 首次注册的内部调用方服务名，仅用于审计，可为 null
     * @return 规范化后实际生效的存储域定义
     */
    AttachStorageDomainDefinition registerExternalStorageDomain(AttachStorageDomainDefinition definition,
                                                                 String registeredBy);

    /**
     * 移除当前实例的存储域运行时注册。
     *
     * <p>外部存储域定义的数据库记录不会因此删除；移除后再次访问会从数据库重新加载。</p>
     * @param storageDomainId   存储域id
     */
    void removeStorageDomain(String storageDomainId);

    /**
     * 列出已注册的存储域配置
     *
     * @return 只读列表
     */
    List<AttachStorageDomainDefinition> listStorageDomain();
}
