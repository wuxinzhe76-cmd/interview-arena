package com.charles.interview.arena.gateway.config;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayFlowRule;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayRuleManager;
import com.alibaba.csp.sentinel.adapter.gateway.sc.SentinelGatewayFilter;
import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.GatewayCallbackManager;
import com.alibaba.csp.sentinel.adapter.gateway.sc.exception.SentinelGatewayBlockExceptionHandler;

import jakarta.annotation.PostConstruct;
import reactor.core.publisher.Mono;

/**
 * Sentinel 网关限流配置
 * <p>
 * 按路由维度分级限流：LLM 类接口（面试/学习）严格令牌桶，题库查询放宽。
 * MVP 用代码内置规则，后续可迁到 Nacos 动态规则数据源。
 */
@Configuration
public class SentinelGatewayConfig {

    @PostConstruct
    public void initRules() {
        Set<GatewayFlowRule> rules = new HashSet<>();
        // 面试/学习：LLM 成本高，严格限流
        rules.add(new GatewayFlowRule("arena-interview-route")
                .setCount(5).setIntervalSec(1));
        rules.add(new GatewayFlowRule("arena-tutor-route")
                .setCount(3).setIntervalSec(1));
        rules.add(new GatewayFlowRule("arena-job-route")
                .setCount(5).setIntervalSec(1));
        // 认证：防撞库
        rules.add(new GatewayFlowRule("arena-auth-route")
                .setCount(10).setIntervalSec(1));
        // 题库查询：读多写少，放宽
        rules.add(new GatewayFlowRule("arena-question-route")
                .setCount(50).setIntervalSec(1));
        GatewayRuleManager.loadRules(rules);

        // 被限流时返回统一 JSON
        GatewayCallbackManager.setBlockHandler((exchange, t) ->
                org.springframework.web.reactive.function.server.ServerResponse
                        .status(HttpStatus.TOO_MANY_REQUESTS)
                        .contentType(MediaType.APPLICATION_JSON)
                        .bodyValue("{\"code\":40300,\"data\":null,\"message\":\"请求过于频繁，请稍后重试\"}"));
    }

    @Bean
    public SentinelGatewayFilter sentinelGatewayFilter() {
        return new SentinelGatewayFilter();
    }

    @Bean
    public SentinelGatewayBlockExceptionHandler sentinelGatewayBlockExceptionHandler(
            org.springframework.beans.factory.ObjectProvider<List<org.springframework.web.reactive.result.view.ViewResolver>> viewResolversProvider,
            org.springframework.http.codec.ServerCodecConfigurer serverCodecConfigurer) {
        return new SentinelGatewayBlockExceptionHandler(
                viewResolversProvider.getIfAvailable(Collections::emptyList),
                serverCodecConfigurer);
    }

    @Bean
    public CorsWebFilter corsWebFilter() {
        CorsConfiguration config = new CorsConfiguration();
        config.addAllowedOriginPattern("*");
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(Collections.singletonList("*"));
        config.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return new CorsWebFilter(source);
    }
}
