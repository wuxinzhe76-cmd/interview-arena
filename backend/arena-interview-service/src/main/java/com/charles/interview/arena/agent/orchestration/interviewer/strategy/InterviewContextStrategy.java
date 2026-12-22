package com.charles.interview.arena.agent.orchestration.interviewer.strategy;

/**
 * 面试上下文策略接口（蓝图 §3.3 双模式扩展点）
 */
public interface InterviewContextStrategy {

    /**
     * 支持的面试模式编号（3=JD+简历压测, 4=简历+题库FSRS查漏）
     */
    int supportedMode();

    /**
     * 构建个性化面试上下文（优先考察主题、优先题号与注入 Prompt）
     */
    InterviewContext buildContext(Long userId, Long bankId);
}
