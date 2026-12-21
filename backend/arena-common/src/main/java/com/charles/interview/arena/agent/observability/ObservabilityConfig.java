package com.charles.interview.arena.agent.observability;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 可观测性 SDK 配置入口
 * <p>
 * Spring Boot 的 AOP 自动配置会在检测到 aspectjweaver 后启用 @Aspect 切面；
 * 这里只负责注册 ObservabilityProperties。
 */
@Configuration
@EnableConfigurationProperties(ObservabilityProperties.class)
public class ObservabilityConfig {
}
