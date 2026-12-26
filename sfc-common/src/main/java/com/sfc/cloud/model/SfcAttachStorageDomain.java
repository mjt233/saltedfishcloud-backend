package com.sfc.cloud.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 外部注册的附属存储域定义（宿主与微服务共享模型）。
 *
 * <p>微服务通过内部注册接口声明自己拥有的存储域，宿主根据该模型完成持久化并返回规范化后的定义。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class SfcAttachStorageDomain {

    /** 存储域唯一标识。 */
    private String id;

    /** 存储域显示名称；为空时由宿主使用存储域 ID。 */
    private String name;

    /** 存储域描述。 */
    private String description;
}
