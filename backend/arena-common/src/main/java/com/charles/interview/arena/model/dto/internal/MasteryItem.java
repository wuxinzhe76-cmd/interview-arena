package com.charles.interview.arena.model.dto.internal;

import java.util.List;

/**
 * 用户题目掌握度项（DeepTutor Gap 分析数据源）
 * masteryScore 由掌握状态映射：mastered=1.0 / learning=0.5 / weak=0.2 / 其他=0.3
 */
public record MasteryItem(
        Long questionId,
        String title,
        List<String> tags,
        Double masteryScore,
        Integer reviewCount) {
}
