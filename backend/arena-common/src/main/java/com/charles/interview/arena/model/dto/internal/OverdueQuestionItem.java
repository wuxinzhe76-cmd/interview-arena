package com.charles.interview.arena.model.dto.internal;

import java.time.LocalDateTime;

/**
 * 服务间内部契约：FSRS 逾期/到期未复习题（供面试模式 4 优先出题）
 */
public record OverdueQuestionItem(
        Long questionId,
        String title,
        Integer state,
        Double stability,
        Integer lapses,
        LocalDateTime nextReviewAt
) {}
