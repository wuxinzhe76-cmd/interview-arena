package com.charles.interview.arena.memory.model;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 记忆模块 DTO 集合（含第一期里程碑 B 复习 Agent 连续会话 DTO）
 */
public final class MemoryDtos {

    private MemoryDtos() {
    }

    /** FSRS 单次复习结果 */
    public record ReviewOutcome(int state, double stability, double difficulty,
                                long intervalDays, LocalDateTime nextReviewAt, String attemptId) {}

    /** 浏览心跳请求（前端每 15s 上报真实停留秒数） */
    public record BrowseRequest(Long questionId, Integer seconds) {}

    /** 点击已背诵请求 */
    public record MemorizedRequest(Long questionId) {}

    /** 提交八股答案请求 */
    public record SubmitAnswerRequest(Long questionId, String answer, Integer durationSeconds) {}

    /** 每日复习时间配置（HH:mm） */
    public record ScheduleConfigRequest(String dailyTime) {}

    /** 提交答案响应：AI 分析 + FSRS 排期 */
    public record SubmitAnswerResult(String attemptId, int score, int rating, String feedback,
                                     List<String> hitPoints, List<String> missingPoints,
                                     long intervalDays, LocalDateTime nextReviewAt, double stability) {}

    /** 今日复习列表项 */
    public record TodayReviewItem(Long questionId, String title, String topicTag,
                                  LocalDateTime nextReviewAt, int state, int reps, int lapses,
                                  double stability, boolean overdue) {}

    // ==================== 复习 Agent 连续会话（里程碑 B） ====================

    public record ReviewSessionStartRequest(Integer limit) {}

    public record ReviewSessionAnswerRequest(String sessionId, String answer, Integer durationSeconds) {}

    public record ReviewSessionQuestionVO(Long questionId, String originalTitle, String variantPrompt,
                                          int index, int total) {}

    public record ReviewSessionStartVO(String sessionId, int total,
                                       ReviewSessionQuestionVO currentQuestion, boolean empty) {}

    public record ReviewSessionAnswerVO(String sessionId, SubmitAnswerResult evaluation,
                                        boolean completed, int completedCount, int total,
                                        double avgScore, ReviewSessionQuestionVO nextQuestion) {}
}
