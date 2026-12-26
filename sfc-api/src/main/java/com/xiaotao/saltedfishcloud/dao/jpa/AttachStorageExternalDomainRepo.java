package com.xiaotao.saltedfishcloud.dao.jpa;

import com.xiaotao.saltedfishcloud.model.po.AttachStorageExternalDomain;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 外部注册的附属存储域定义仓库。
 *
 * <p>存储域标识 {@link AttachStorageExternalDomain#getDomainId()} 是实体主键，可直接通过
 * {@code findById} 查询。</p>
 */
public interface AttachStorageExternalDomainRepo extends JpaRepository<AttachStorageExternalDomain, String> {
}
