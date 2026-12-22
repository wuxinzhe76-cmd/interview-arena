package com.charles.interview.arena.agent.orchestration.interviewer.strategy;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.charles.interview.arena.agent.client.JobServiceClient;
import com.charles.interview.arena.agent.client.JobServiceClient.JdSkill;
import com.charles.interview.arena.agent.client.JobServiceClient.TargetJobSnapshot;
import com.charles.interview.arena.model.enums.InterviewModeEnum;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 面试模式 3：基于目标职位（JD）与简历的实战压测策略（蓝图 §3.3 模式一）
 * <p>
 * 1. 从 arena-job-service 拉取目标岗位结构化 JD 与用户最新简历；
 * 2. 计算 Skill Gap（JD 高频要求但简历未覆盖的技能，按权重降序）；
 * 3. 将目标岗位、Skill Gap 列表与简历项目经历拼装为上下文，引导面试官优先压测短板与深挖项目故障排查。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JdResumeInterviewStrategy implements InterviewContextStrategy {

    private final JobServiceClient jobServiceClient;

    @Override
    public int supportedMode() {
        return InterviewModeEnum.JD_RESUME.getValue();
    }

    @Override
    public InterviewContext buildContext(Long userId, Long bankId) {
        TargetJobSnapshot snapshot = jobServiceClient.getTargetJob(userId);
        if (snapshot == null || snapshot.jobTitle().isBlank()) {
            log.info("用户 {} 未锁定目标岗位或招聘服务不可用，模式 3 降级为通用压测上下文", userId);
            return new InterviewContext(
                    supportedMode(),
                    InterviewModeEnum.JD_RESUME.getMessage(),
                    "【实战压测模式】当前未检测到目标岗位 JD，请以大厂高并发实战与线上故障排查视角深入追问。",
                    List.of(),
                    List.of(),
                    "未绑定目标岗位，已降级为通用大厂实战压测");
        }

        Set<String> normalizedResume = snapshot.resumeSkills().stream()
                .map(s -> s.toLowerCase(Locale.ROOT).replaceAll("\\s+", ""))
                .collect(Collectors.toSet());

        List<JdSkill> sortedJd = snapshot.jdSkills().stream()
                .sorted(Comparator.comparingInt(JdSkill::weight).reversed())
                .toList();

        List<String> gapSkills = sortedJd.stream()
                .filter(s -> !normalizedResume.contains(s.name().toLowerCase(Locale.ROOT).replaceAll("\\s+", "")))
                .map(JdSkill::name)
                .toList();

        List<String> priorityTopics = !gapSkills.isEmpty()
                ? gapSkills.stream().limit(5).toList()
                : sortedJd.stream().map(JdSkill::name).limit(5).toList();

        StringBuilder prompt = new StringBuilder();
        prompt.append("【面试模式：JD + 简历实战压测】\n");
        prompt.append("目标岗位：").append(snapshot.company()).append(" - ").append(snapshot.jobTitle()).append("\n");
        if (!gapSkills.isEmpty()) {
            prompt.append("重点 Skill Gap（JD 高频要求但简历未覆盖，优先考察）：")
                    .append(String.join("、", gapSkills.stream().limit(6).toList())).append("\n");
        }
        if (!snapshot.resumeSkills().isEmpty()) {
            prompt.append("候选人简历技术栈：")
                    .append(String.join("、", snapshot.resumeSkills().stream().limit(8).toList())).append("\n");
        }
        if (!snapshot.resumeProjects().isEmpty()) {
            prompt.append("候选人核心项目（可结合当前题目做场景深挖与故障排查追问）：\n");
            snapshot.resumeProjects().stream().limit(3)
                    .forEach(p -> prompt.append("- ").append(p).append("\n"));
        }
        prompt.append("追问要求：优先针对 Skill Gap 和生产故障排查场景施压，追问底层原理与边界权衡。");

        String summary = String.format("目标岗位：%s %s｜优先压测 Gap：%s",
                snapshot.company(), snapshot.jobTitle(),
                priorityTopics.isEmpty() ? "综合能力" : String.join("、", priorityTopics));

        return new InterviewContext(
                supportedMode(),
                InterviewModeEnum.JD_RESUME.getMessage(),
                prompt.toString(),
                priorityTopics,
                List.of(),
                summary);
    }
}
