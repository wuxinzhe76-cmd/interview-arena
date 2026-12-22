package com.charles.interview.arena.agent.tool.impl;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Component;

import com.charles.interview.arena.agent.client.QuestionServiceClient;
import com.charles.interview.arena.agent.guardrail.tool.ToolPermission;
import com.charles.interview.arena.agent.memory.MemoryFacade;
import com.charles.interview.arena.agent.memory.semantic.model.WeakPoint;
import com.charles.interview.arena.agent.tool.api.ToolInput;
import com.charles.interview.arena.agent.tool.api.ToolResult;
import com.charles.interview.arena.mapper.InterviewSessionMapper;
import com.charles.interview.arena.model.dto.internal.QuestionPickRequest;
import com.charles.interview.arena.model.entity.InterviewSession;
import com.charles.interview.arena.model.entity.Question;
import com.charles.interview.arena.model.enums.InterviewModeEnum;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 抽题工具（支持常规模式 1/2 + 策略驱动双模式 3/4）
 * <p>
 * 优先级：策略指定逾期题号 -> 策略指定 Gap/薄弱点主题 -> 历史顽固薄弱点 -> 题库/全库随机。
 * 返回前始终抹除参考答案，防 ReAct Prompt 泄露。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PickQuestionTool implements com.charles.interview.arena.agent.tool.api.Tool {

    private final QuestionServiceClient questionServiceClient;
    private final InterviewSessionMapper sessionMapper;
    private final MemoryFacade memoryFacade;

    @Override
    public String getName() { return "pickQuestion"; }

    @Override
    public String getDescription() { return "从题库抽取一道新题（自动排除本场已考过的题目，并切换为当前题目）"; }

    @Override
    public String getInputSchema() {
        return "{}（无需参数，面试模式与题库信息自动从当前会话获取）";
    }

    @Override
    public ToolPermission.Level getPermissionLevel() { return ToolPermission.Level.READ; }

    @Override
    @SuppressWarnings("unchecked")
    public ToolResult execute(ToolInput input) {
        Long sessionId = input.getSessionId();
        Long userId = input.getUserId();
        boolean isFirst = Boolean.TRUE.equals(input.getParam("isFirst", Boolean.class));
        boolean excludeUsed = !Boolean.FALSE.equals(input.getParam("excludeUsed", Boolean.class));
        List<Long> priorityQuestionIds = input.getParam("priorityQuestionIds", List.class);
        List<String> priorityTopics = input.getParam("priorityTopics", List.class);

        Integer mode = input.getParam("mode", Integer.class);
        Long bankId = input.getParam("bankId", Long.class);
        if (mode == null && sessionId != null) {
            InterviewSession session = sessionMapper.selectById(sessionId);
            if (session != null) {
                mode = session.getMode();
                bankId = session.getBankId();
            }
        }

        InterviewModeEnum modeEnum = InterviewModeEnum.fromValue(mode);
        if (modeEnum == null) {
            return ToolResult.failure("面试模式非法: mode=" + mode);
        }

        Set<String> usedIds = excludeUsed ? getUsedQuestionIds(sessionId) : Collections.emptySet();
        Question question = pickByStrategyHints(priorityQuestionIds, priorityTopics, usedIds);

        if (question == null) {
            if (isFirst) {
                question = pickFirstWithMemory(modeEnum, bankId, userId);
            } else {
                question = pickQuestion(modeEnum, bankId, usedIds);
            }
        }

        if (question == null) {
            return ToolResult.failure("题库中暂无可用题目");
        }

        if (sessionId != null) {
            memoryFacade.setCurrentQuestion(sessionId, question.getId());
            memoryFacade.resetQuestionRound(sessionId);
            memoryFacade.addUsedQuestion(sessionId, question.getId());
        }

        log.info("抽题成功: questionId={}, title={}, mode={}, isFirst={}",
                question.getId(), question.getTitle(), modeEnum.getValue(), isFirst);
        return ToolResult.success(withoutAnswer(question));
    }

    private Question pickByStrategyHints(List<Long> priorityQuestionIds,
                                         List<String> priorityTopics,
                                         Set<String> usedIds) {
        // 1. 优先命中 FSRS 逾期未复习题号
        if (priorityQuestionIds != null) {
            for (Long qid : priorityQuestionIds) {
                if (qid == null || usedIds.contains(String.valueOf(qid))) {
                    continue;
                }
                try {
                    var resp = questionServiceClient.getQuestion(qid);
                    if (resp != null && resp.getData() != null) {
                        return resp.getData();
                    }
                } catch (Exception e) {
                    log.debug("按优先题号抽题失败，尝试下一项: qid={}, err={}", qid, e.getMessage());
                }
            }
        }

        // 2. 优先按 JD Gap / 简历技术栈主题抽题
        if (priorityTopics != null) {
            List<Long> exclude = usedIds.stream().map(Long::parseLong).toList();
            for (String topic : priorityTopics) {
                if (topic == null || topic.isBlank()) {
                    continue;
                }
                try {
                    var resp = questionServiceClient.pickQuestion(
                            new QuestionPickRequest(null, null, exclude, topic.trim()));
                    if (resp != null && resp.getData() != null
                            && !usedIds.contains(String.valueOf(resp.getData().getId()))) {
                        return resp.getData();
                    }
                } catch (Exception e) {
                    log.debug("按主题抽题失败，尝试下一主题: topic={}, err={}", topic, e.getMessage());
                }
            }
        }
        return null;
    }

    private Question withoutAnswer(Question question) {
        Question safe = new Question();
        BeanUtils.copyProperties(question, safe);
        safe.setAnswer(null);
        return safe;
    }

    private Question pickFirstWithMemory(InterviewModeEnum mode, Long bankId, Long userId) {
        try {
            var profile = memoryFacade.retrieveProfile(userId);
            if (profile == null || profile.getTotalInterviews() == 0) {
                return pickQuestion(mode, bankId, Collections.emptySet());
            }

            List<WeakPoint> weakPoints = memoryFacade.retrievePersistentWeakPoints(userId);
            if (weakPoints != null && !weakPoints.isEmpty()) {
                WeakPoint worst = weakPoints.get(0);
                var resp = questionServiceClient.pickQuestion(
                        new QuestionPickRequest(null, null, null, worst.getTopic()));
                Question q = resp != null ? resp.getData() : null;
                if (q != null) return q;
            }
        } catch (Exception e) {
            log.warn("记忆驱动出题失败，降级为随机抽题: userId={}, err={}", userId, e.getMessage());
        }
        return pickQuestion(mode, bankId, Collections.emptySet());
    }

    private Set<String> getUsedQuestionIds(Long sessionId) {
        if (sessionId == null) return Collections.emptySet();
        Set<String> usedIds = memoryFacade.getUsedQuestions(sessionId);
        return usedIds != null ? usedIds : Collections.emptySet();
    }

    private Question pickQuestion(InterviewModeEnum mode, Long bankId, Set<String> excludeIds) {
        List<Long> ids = excludeIds.stream().map(Long::parseLong).toList();
        Integer queryMode = (mode == InterviewModeEnum.SPECIFIED_BANK) ? 1 : 2;
        var resp = questionServiceClient.pickQuestion(
                new QuestionPickRequest(queryMode, bankId, ids, null));
        return resp != null ? resp.getData() : null;
    }
}
