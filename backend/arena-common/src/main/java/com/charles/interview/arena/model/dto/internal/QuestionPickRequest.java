package com.charles.interview.arena.model.dto.internal;

import java.util.List;

/**
 * 内部抽题请求（面试服务 → 题库服务 / Python 服务共用契约）
 * <p>
 * topic 非空时优先按标题模糊匹配（记忆驱动薄弱点出题）；
 * 否则按 mode 抽题：1=指定题库（bankId 必填），2=全库随机。
 * excludeIds 排除本场已考过的题目。
 */
public record QuestionPickRequest(
        Integer mode,
        Long bankId,
        List<Long> excludeIds,
        String topic) {
}
