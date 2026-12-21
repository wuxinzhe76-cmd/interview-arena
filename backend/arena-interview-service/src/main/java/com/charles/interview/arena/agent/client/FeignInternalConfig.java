package com.charles.interview.arena.agent.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

import feign.RequestInterceptor;

/**
 * Feign 内部调用配置：注入服务间共享密钥头
 * 与题库服务 InternalApiController 的校验口径一致（环境变量 INTERNAL_TOKEN）
 */
public class FeignInternalConfig {

    @Value("${INTERNAL_TOKEN:arena-internal-2026}")
    private String internalToken;

    @Bean
    public RequestInterceptor internalTokenInterceptor() {
        return template -> template.header("X-Internal-Token", internalToken);
    }
}
