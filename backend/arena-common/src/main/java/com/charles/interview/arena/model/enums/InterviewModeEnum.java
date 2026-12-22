package com.charles.interview.arena.model.enums;

import lombok.Getter;

/**
 * 面试模式枚举
 * <ul>
 *   <li>1 - 指定题库</li>
 *   <li>2 - 大厂随机</li>
 *   <li>3 - JD + 简历实战压测（微服务蓝图模式一）</li>
 *   <li>4 - 简历 + 题库/FSRS 融合查漏（微服务蓝图模式二）</li>
 * </ul>
 */
@Getter
public enum InterviewModeEnum {

    SPECIFIED_BANK(1, "指定题库"),
    RANDOM_BIG_TECH(2, "大厂随机"),
    JD_RESUME(3, "JD+简历实战压测"),
    RESUME_BANK_FSRS(4, "简历+题库FSRS查漏");

    private final Integer value;
    private final String message;

    InterviewModeEnum(Integer value, String message) {
        this.value = value;
        this.message = message;
    }

    public static InterviewModeEnum fromValue(Integer value) {
        if (value == null) {
            return null;
        }
        for (InterviewModeEnum m : values()) {
            if (m.value.equals(value)) {
                return m;
            }
        }
        return null;
    }
}
