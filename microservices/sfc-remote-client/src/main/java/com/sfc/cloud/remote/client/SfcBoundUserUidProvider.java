package com.sfc.cloud.remote.client;

/**
 * 远程调用用户身份 uid 提供者（可选 SPI）。
 *
 * <p>当出站调用发生在没有 HTTP 请求上下文的线程（例如工具虚拟线程）时，消费方通过本接口
 * 提供已认证并绑定到当前执行线程的用户 uid，供 {@code X-Sfc-Uid} 身份头透传使用。
 * 该头只在 core 已校验内部调用凭证的 {@code /api/internal/**} 请求中被信任。</p>
 */
@FunctionalInterface
public interface SfcBoundUserUidProvider {

    /**
     * 获取当前执行线程绑定的用户 uid。
     *
     * @return 用户 uid；无绑定用户或匿名时返回 {@code null}
     */
    Long getBoundUid();
}
