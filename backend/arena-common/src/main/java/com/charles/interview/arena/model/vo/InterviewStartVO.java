package com.charles.interview.arena.model.vo;

import java.util.List;

import lombok.Data;

/**
 * 开始面试响应 VO
 */
@Data
public class InterviewStartVO {

    /** 面试会话 ID */
    private Long sessionId;

    /** 开场提问内容 */
    private String openingQuestion;

    /** 双模式上下文摘要（如目标岗位 + Skill Gap / FSRS 查漏说明） */
    private String strategySummary;

    /** 本场优先考察知识点 */
    private List<String> focusTopics;
}
