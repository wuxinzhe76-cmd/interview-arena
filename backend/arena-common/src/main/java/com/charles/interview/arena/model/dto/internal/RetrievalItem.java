package com.charles.interview.arena.model.dto.internal;

import java.util.List;

/**
 * 内部检索结果项（精排后的题目片段）
 */
public record RetrievalItem(
        Long questionId,
        String title,
        String content,
        String answer,
        List<String> tags,
        Double score) {
}
