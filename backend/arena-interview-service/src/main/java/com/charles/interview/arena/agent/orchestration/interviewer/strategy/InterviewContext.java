package com.charles.interview.arena.agent.orchestration.interviewer.strategy;

import java.util.Collections;
import java.util.List;

/**
 * 面试上下文策略产物：驱动首题抽取、Prompt 个性化注入与前端策略展示
 */
public record InterviewContext(
        int mode,
        String modeName,
        String contextPrompt,
        List<String> priorityTopics,
        List<Long> priorityQuestionIds,
        String summary
) {
    public InterviewContext {
        priorityTopics = priorityTopics != null ? priorityTopics : Collections.emptyList();
        priorityQuestionIds = priorityQuestionIds != null ? priorityQuestionIds : Collections.emptyList();
    }

    public static InterviewContext empty(int mode, String modeName) {
        return new InterviewContext(mode, modeName, "", Collections.emptyList(), Collections.emptyList(), modeName);
    }
}
