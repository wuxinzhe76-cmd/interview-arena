package com.charles.interview.arena.gateway.config;

import java.util.ArrayList;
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

import com.alibaba.csp.sentinel.adapter.gateway.common.SentinelGatewayConstants;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayFlowRule;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayParamFlowItem;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayRuleManager;
import com.alibaba.csp.sentinel.adapter.gateway.sc.SentinelGatewayFilter;
import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.GatewayCallbackManager;
import com.alibaba.csp.sentinel.adapter.gateway.sc.exception.SentinelGatewayBlockExceptionHandler;
import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeException;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRule;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager;

import jakarta.annotation.PostConstruct;

/**
 * Sentinel 工业级网关流控与熔断降级配置
 * <p>
 * 三层流量治理：
 * <ol>
 *   <li>路由级 QPS 令牌桶限流（LLM 接口严格、题库查询放宽）</li>
 *   <li>单 IP 热点参数防刷限流（防止单客户端撞库或刷爆 LLM 额度）</li>
 *   <li>熔断降级规则（慢调用比例 + 异常比例，下游故障快速失败返回统一降级 JSON）</li>
 * </ol>
 */
@Configuration
public class SentinelGatewayConfig {

    @PostConstruct
    public void initRules() {
        loadGatewayFlowRules();
        loadDegradeRules();
        registerBlockHandler();
    }

    /**
     * 加载路由级 + 单 IP 参数级限流规则（支持运行时热重载）
     */
    public void loadGatewayFlowRules() {
        Set<GatewayFlowRule> rules = new HashSet<>();

        // 1. 路由级总 QPS 保护
        rules.add(new GatewayFlowRule("arena-interview-route")
                .setCount(5).setIntervalSec(1));
        rules.add(new GatewayFlowRule("arena-deeptutor-route")
                .setCount(60).setIntervalSec(1));
        rules.add(new GatewayFlowRule("arena-deeptutor-ws-route")
                .setCount(20).setIntervalSec(1));
        rules.add(new GatewayFlowRule("arena-job-route")
                .setCount(5).setIntervalSec(1));
        rules.add(new GatewayFlowRule("arena-auth-route")
                .setCount(10).setIntervalSec(1));
        rules.add(new GatewayFlowRule("arena-question-route")
                .setCount(50).setIntervalSec(1));

        // 2. 单 IP 维度热点防刷（防单人撞库/刷爆 LLM Token）
        rules.add(new GatewayFlowRule("arena-auth-route")
                .setCount(5).setIntervalSec(1)
                .setParamItem(new GatewayParamFlowItem()
                        .setParseStrategy(SentinelGatewayConstants.PARAM_PARSE_STRATEGY_CLIENT_IP)));
        rules.add(new GatewayFlowRule("arena-interview-route")
                .setCount(2).setIntervalSec(1)
                .setParamItem(new GatewayParamFlowItem()
                        .setParseStrategy(SentinelGatewayConstants.PARAM_PARSE_STRATEGY_CLIENT_IP)));
        rules.add(new GatewayFlowRule("arena-deeptutor-route")
                .setCount(30).setIntervalSec(1)
                .setParamItem(new GatewayParamFlowItem()
                        .setParseStrategy(SentinelGatewayConstants.PARAM_PARSE_STRATEGY_CLIENT_IP)));
        rules.add(new GatewayFlowRule("arena-deeptutor-ws-route")
                .setCount(10).setIntervalSec(1)
                .setParamItem(new GatewayParamFlowItem()
                        .setParseStrategy(SentinelGatewayConstants.PARAM_PARSE_STRATEGY_CLIENT_IP)));

        GatewayRuleManager.loadRules(rules);
    }

    /**
     * 加载熔断降级规则（异常比例 + 慢调用比例），防止下游服务雪崩拖垮网关
     */
    public void loadDegradeRules() {
        List<DegradeRule> degradeRules = new ArrayList<>();

        // 下游 LLM/DeepTutor/Python 服务异常比例 >= 50%（至少 5 次请求）-> 熔断 15s
        for (String routeId : List.of("arena-interview-route", "arena-deeptutor-route", "arena-job-route")) {
            degradeRules.add(new DegradeRule(routeId)
                    .setGrade(RuleConstant.DEGRADE_GRADE_EXCEPTION_RATIO)
                    .setCount(0.5)
                    .setMinRequestAmount(5)
                    .setStatIntervalMs(10_000)
                    .setTimeWindow(15));
        }

        // 题库读多写少服务：慢调用(>3s)比例 >= 60% -> 熔断 10s
        degradeRules.add(new DegradeRule("arena-question-route")
                .setGrade(RuleConstant.DEGRADE_GRADE_RT)
                .setCount(3000)
                .setSlowRatioThreshold(0.6)
                .setMinRequestAmount(10)
                .setStatIntervalMs(10_000)
                .setTimeWindow(10));

        DegradeRuleManager.loadRules(degradeRules);
    }

    /**
     * 区分「熔断降级」与「限流拦截」返回语义化统一 JSON
     */
    private void registerBlockHandler() {
        GatewayCallbackManager.setBlockHandler((exchange, t) -> {
            if (t instanceof DegradeException) {
                return org.springframework.web.reactive.function.server.ServerResponse
                        .status(HttpStatus.SERVICE_UNAVAILABLE)
                        .contentType(MediaType.APPLICATION_JSON)
                        .bodyValue("{\"code\":50300,\"data\":null,\"message\":\"下游服务繁忙，已触发熔断降级，请稍后重试\"}");
            }
            return org.springframework.web.reactive.function.server.ServerResponse
                    .status(HttpStatus.TOO_MANY_REQUESTS)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"code\":40300,\"data\":null,\"message\":\"请求过于频繁，请稍后重试\"}");
        });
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
