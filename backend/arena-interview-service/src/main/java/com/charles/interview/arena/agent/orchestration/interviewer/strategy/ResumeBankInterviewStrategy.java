package com.charles.interview.arena.agent.orchestration.interviewer.strategy;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.charles.interview.arena.agent.client.JobServiceClient;
import com.charles.interview.arena.agent.client.JobServiceClient.TargetJobSnapshot;
import com.charles.interview.arena.agent.client.QuestionServiceClient;
import com.charles.interview.arena.agent.memory.MemoryFacade;
import com.charles.interview.arena.agent.memory.semantic.model.WeakPoint;
import com.charles.interview.arena.common.BaseResponse;
import com.charles.interview.arena.model.dto.internal.OverdueQuestionItem;
import com.charles.interview.arena.model.enums.InterviewModeEnum;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 面试模式 4：基于简历与题库/FSRS 融合的系统查漏策略（蓝图 §3.3 模式二）
 * <p>
 * 出题优先级：顽固薄弱点（连续低分） > FSRS 逾期未复习题 > 简历技术栈相关高频八股。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResumeBankInterviewStrategy implements InterviewContextStrategy {

    private final MemoryFacade memoryFacade;
    private final QuestionServiceClient questionServiceClient;
    private final JobServiceClient jobServiceClient;

    @Override
    public int supportedMode() {
        return InterviewModeEnum.RESUME_BANK_FSRS.getValue();
    }

    @Override
    public InterviewContext buildContext(Long userId, Long bankId) {
        Set<String> priorityTopics = new LinkedHashSet<>();
        List<Long> priorityQuestionIds = new ArrayList<>();
        StringBuilder prompt = new StringBuilder();
        prompt.append("【面试模式：简历 + 题库/FSRS 系统查漏】\n");

        // 1. 顽固薄弱点（最高优先级）
        try {
            List<WeakPoint> weakPoints = memoryFacade.retrievePersistentWeakPoints(userId);
            if (weakPoints != null && !weakPoints.isEmpty()) {
                List<String> weakTopics = weakPoints.stream().limit(3).map(WeakPoint::getTopic).toList();
                priorityTopics.addAll(weakTopics);
                prompt.append("1) 历史顽固薄弱点（最高优先级，务必深挖确认是否真正掌握）：")
                        .append(String.join("、", weakTopics)).append("\n");
            }
        } catch (Exception e) {
            log.warn("加载顽固薄弱点失败: userId={}, err={}", userId, e.getMessage());
        }

        // 2. FSRS 逾期未复习题（次高优先级）
        try {
            BaseResponse<List<OverdueQuestionItem>> resp = questionServiceClient.getOverdueQuestions(userId, 10);
            List<OverdueQuestionItem> overdue = resp != null ? resp.getData() : null;
            if (overdue != null && !overdue.isEmpty()) {
                overdue.stream().limit(5).forEach(item -> priorityQuestionIds.add(item.questionId()));
                List<String> titles = overdue.stream().limit(3).map(OverdueQuestionItem::title).toList();
                prompt.append("2) FSRS 记忆曲线到期/逾期题（请用变式场景检验真实回忆度）：")
                        .append(String.join("、", titles)).append("\n");
            }
        } catch (Exception e) {
            log.warn("加载 FSRS 逾期复习题失败: userId={}, err={}", userId, e.getMessage());
        }

        // 3. 简历技术栈标签补充
        try {
            TargetJobSnapshot snapshot = jobServiceClient.getTargetJob(userId);
            if (snapshot != null && !snapshot.resumeSkills().isEmpty()) {
                List<String> resumeTop = snapshot.resumeSkills().stream().limit(5).toList();
                priorityTopics.addAll(resumeTop);
                prompt.append("3) 简历技术栈关联高频考点：").append(String.join("、", resumeTop)).append("\n");
            }
        } catch (Exception e) {
            log.warn("加载简历技能降级: userId={}, err={}", userId, e.getMessage());
        }

        prompt.append("考察策略：围绕薄弱点与逾期题进行由浅入深的变式追问，帮助候选人彻底补齐盲区。");

        List<String> topicList = new ArrayList<>(priorityTopics);
        String summary = String.format("查漏画像：逾期题 %d 道｜重点考察：%s",
                priorityQuestionIds.size(),
                topicList.isEmpty() ? "全库查漏" : String.join("、", topicList.stream().limit(4).toList()));

        return new InterviewContext(
                supportedMode(),
                InterviewModeEnum.RESUME_BANK_FSRS.getMessage(),
                prompt.toString(),
                topicList,
                priorityQuestionIds,
                summary);
    }
}
