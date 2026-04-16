package com.example.livestreaming.config; // 新增原因：需要为 WebSocket 容器设置消息缓冲区；用途：避免二进制分片因默认大小限制被断开/丢弃

import org.springframework.context.annotation.Bean; // 新增原因：需要声明 Spring Bean；用途：向容器注册自定义 WebSocket 配置
import org.springframework.context.annotation.Configuration; // 新增原因：标记配置类；用途：让 Spring 扫描并生效
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean; // 新增原因：这是 Spring 提供的容器配置入口；用途：设置 maxText/maxBinary 等限制

@Configuration // 新增原因：让 Spring Boot 自动加载该配置；用途：启动时应用 WebSocket 缓冲区设置
public class WebSocketContainerConfig { // 新增原因：集中管理容器级 WebSocket 参数；用途：避免散落在业务 handler 中

    @Bean // 新增原因：需要把工厂 Bean 注入到容器；用途：让底层 WebSocket 实现读取这些配置
    public ServletServerContainerFactoryBean createWebSocketContainer() { // 新增原因：Spring WebSocket 需要该 Bean 才能设置缓冲区；用途：提高可传输的消息大小
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean(); // 新增原因：创建容器配置对象；用途：承载后续参数设置
        container.setMaxTextMessageBufferSize(2 * 1024 * 1024); // 新增原因：聊天/控制消息可能包含 JSON；用途：避免文本消息过大被拒（2MB）
        container.setMaxBinaryMessageBufferSize(2 * 1024 * 1024); // 新增原因：视频分片为二进制；用途：避免分片超过默认限制导致断连（2MB）
        container.setMaxSessionIdleTimeout(60_000L); // 新增原因：空闲时可能被关闭；用途：给直播间更合理的空闲超时（60s）
        return container; // 新增原因：返回 Bean；用途：让 Spring 注册并生效
    } // 新增原因：结束方法；用途：保持结构清晰
} // 新增原因：结束类定义；用途：完成 WebSocket 容器配置

