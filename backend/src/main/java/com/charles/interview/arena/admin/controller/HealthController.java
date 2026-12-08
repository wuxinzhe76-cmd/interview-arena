package com.charles.interview.arena.admin.controller;

import java.sql.Connection;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.charles.interview.arena.agent.rag.model.QuestionEsDoc;
import com.charles.interview.arena.common.BaseResponse;
import com.charles.interview.arena.common.ResultUtils;

import lombok.RequiredArgsConstructor;

/**
 * 健康检查
 * <p>
 * 除进程存活外，同时探测核心依赖（MySQL / Redis / Elasticsearch），
 * 便于部署脚本和运维快速定位“服务活着但功能不可用”的情况。
 */
@RestController
@RequiredArgsConstructor
public class HealthController {

    private final DataSource dataSource;
    private final StringRedisTemplate redisTemplate;
    private final ElasticsearchOperations elasticsearchOperations;

    @GetMapping("/api/health")
    public BaseResponse<Map<String, String>> health() {
        Map<String, String> result = new HashMap<>();
        result.put("service", "interview-arena");

        result.put("mysql", check(() -> {
            try (Connection connection = dataSource.getConnection()) {
                return connection.isValid(2) ? "ok" : "down";
            } catch (Exception e) {
                return "down";
            }
        }));
        result.put("redis", check(() -> {
            redisTemplate.hasKey("__health_probe__");
            return "ok";
        }));
        result.put("elasticsearch", check(() ->
                elasticsearchOperations.indexOps(QuestionEsDoc.class).exists() ? "ok" : "index-missing"));

        boolean healthy = "ok".equals(result.get("mysql"))
                && "ok".equals(result.get("redis"))
                && "ok".equals(result.get("elasticsearch"));
        result.put("status", healthy ? "ok" : "degraded");
        return ResultUtils.success(result);
    }

    private String check(Supplier<String> probe) {
        try {
            return probe.get();
        } catch (Exception e) {
            return "down";
        }
    }
}
