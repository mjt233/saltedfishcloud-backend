package com.sfc.rpc.config;

import com.sfc.rpc.*;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * RPC 模块自动配置类。
 * <p>
 * 使用 {@link Import} 显式注册各组件，避免包扫描带来的类路径遍历开销，提升启动速度。
 * RPC 统一基于 {@link MQRPCInvoker} 实现，底层通过 {@code MQService} 收发消息。
 */
@Configuration
@Import({
        DefaultRPCRegistry.class,
        MQRPCInvoker.class,
        RPCRegistryStore.class
})
public class RpcAutoConfiguration {

    /**
     * 注册默认 RPC 管理器。
     *
     * @param invoker  RPC 调用器
     * @param registry RPC 注册中心
     * @return {@link DefaultRPCManager} 实例
     */
    @Bean
    public RPCManager rpcManager(RPCInvoker invoker, RPCRegistry registry) {
        return new DefaultRPCManager(invoker, registry);
    }
}
