package com.charles.interview.arena.agent.client;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

/**
 * 招聘服务（arena-job-service · Python FastAPI）跨语言内部调用客户端
 * <p>
 * 拉取用户锁定的目标岗位 JD 技能树 + 最新简历技能与项目，供面试模式 3（JD+简历压测）
 * 与模式 4（简历+题库 FSRS 查漏）使用。
 * 下游不可用或用户未锁定目标岗位时降级返回 null，绝不阻断面试流程。
 */
@Slf4j
@Component
public class JobServiceClient {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String internalToken;

    public JobServiceClient(
            ObjectMapper objectMapper,
            @Value("${JOB_SERVICE_URL:http://arena-job-service:8001}") String jobServiceUrl,
            @Value("${INTERNAL_TOKEN:arena-internal-2026}") String internalToken) {
        this.objectMapper = objectMapper;
        this.internalToken = internalToken;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(3).toMillis());
        factory.setReadTimeout((int) Duration.ofSeconds(5).toMillis());
        this.restClient = RestClient.builder()
                .baseUrl(jobServiceUrl)
                .requestFactory(factory)
                .build();
    }

    /**
     * 拉取用户当前目标岗位与最新简历结构化信息
     */
    public TargetJobSnapshot getTargetJob(Long userId) {
        if (userId == null) {
            return null;
        }
        try {
            String raw = restClient.get()
                    .uri("/api/job/internal/target/{userId}", userId)
                    .header("X-Internal-Token", internalToken)
                    .retrieve()
                    .body(String.class);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            JsonNode root = objectMapper.readTree(raw);
            if (root.path("code").asInt(-1) != 0) {
                return null;
            }
            JsonNode data = root.path("data");
            if (data.isMissingNode() || data.isNull()) {
                return null;
            }
            JsonNode job = data.path("job");
            String jobTitle = job.path("title").asText("");
            String company = job.path("company").asText("");
            String jdText = job.path("jdText").asText("");

            List<JdSkill> jdSkills = new ArrayList<>();
            if (data.path("skills").isArray()) {
                for (JsonNode s : data.path("skills")) {
                    String name = s.path("name").asText("").trim();
                    if (!name.isEmpty()) {
                        jdSkills.add(new JdSkill(
                                name,
                                s.path("level").asText("熟悉"),
                                s.path("weight").asInt(3)));
                    }
                }
            }

            List<String> resumeSkills = new ArrayList<>();
            if (data.path("resumeSkills").isArray()) {
                for (JsonNode rs : data.path("resumeSkills")) {
                    String val = rs.isTextual() ? rs.asText() : rs.path("name").asText("");
                    if (!val.isBlank()) {
                        resumeSkills.add(val.trim());
                    }
                }
            }

            List<String> resumeProjects = new ArrayList<>();
            if (data.path("resumeProjects").isArray()) {
                for (JsonNode p : data.path("resumeProjects")) {
                    if (p.isTextual()) {
                        resumeProjects.add(p.asText());
                    } else {
                        String pName = p.path("name").asText("");
                        String pDesc = p.path("summary").asText(p.path("description").asText(""));
                        String combined = (pName + (pDesc.isBlank() ? "" : "：" + pDesc)).trim();
                        if (!combined.isEmpty()) {
                            resumeProjects.add(combined);
                        }
                    }
                }
            }

            return new TargetJobSnapshot(jobTitle, company, jdText, jdSkills, resumeSkills, resumeProjects);
        } catch (Exception e) {
            log.warn("调用 arena-job-service 拉取目标岗位降级: userId={}, err={}", userId, e.getMessage());
            return null;
        }
    }

    public record JdSkill(String name, String level, int weight) {}

    public record TargetJobSnapshot(
            String jobTitle,
            String company,
            String jdText,
            List<JdSkill> jdSkills,
            List<String> resumeSkills,
            List<String> resumeProjects) {

        public TargetJobSnapshot {
            jdSkills = jdSkills != null ? jdSkills : Collections.emptyList();
            resumeSkills = resumeSkills != null ? resumeSkills : Collections.emptyList();
            resumeProjects = resumeProjects != null ? resumeProjects : Collections.emptyList();
        }
    }
}
