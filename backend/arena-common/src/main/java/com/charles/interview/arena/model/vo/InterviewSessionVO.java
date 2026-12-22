package com.charles.interview.arena.model.vo;

import java.time.LocalDateTime;

import lombok.Data;

/**
 * 面试历史会话列表项 VO
 */
@Data
public class InterviewSessionVO {

    private Long sessionId;

    private Integer mode;

    private String modeName;

    private Long bankId;

    /** 0-进行中, 1-已结束(生成中), 2-报告已就绪 */
    private Integer status;

    private Integer score;

    private LocalDateTime createTime;
}
