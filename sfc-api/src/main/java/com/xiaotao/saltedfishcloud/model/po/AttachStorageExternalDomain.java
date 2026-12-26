package com.xiaotao.saltedfishcloud.model.po;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.Date;

/**
 * 外部服务注册的附属存储（AttachStorage）存储域定义。
 *
 * <p>该表只保存由 core 之外的服务通过内部接口注册的存储域，是外部存储域定义的持久化事实源。
 * 内置存储域仍由 {@code @AttachStorageInject} 在进程内注册，不写入本表。</p>
 */
@Entity
@Table(name = "attach_storage_external_domain")
@Getter
@Setter
@NoArgsConstructor
public class AttachStorageExternalDomain {

    /** 存储域唯一标识，同时作为主键。 */
    @Id
    @Column(name = "domain_id", nullable = false, length = 128)
    private String domainId;

    /** 存储域显示名称。 */
    @Column(nullable = false, length = 128)
    private String name;

    /** 存储域描述。 */
    @Column(length = 512)
    private String description;

    /** 首次注册该存储域的内部调用方服务名，仅用于审计。 */
    @Column(name = "registered_by", length = 128)
    private String registeredBy;

    /** 存储域首次注册的持久化时间。 */
    @Column(name = "create_at", nullable = false)
    private Date createAt;
}
