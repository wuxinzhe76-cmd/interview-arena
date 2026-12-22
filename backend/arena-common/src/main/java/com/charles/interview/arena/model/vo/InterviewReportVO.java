package com.charles.interview.arena.model.vo;

import java.time.LocalDateTime;
import java.util.List;

import lombok.Data;

/**
 * 面试综合评估报告 VO
 */
@Data
public class InterviewReportVO {

    private Long sessionId;

    private Integer mode;

    /** 0-进行中, 1-报告生成中, 2-报告已就绪 */
    private Integer status;

    private Integer overallScore;

    private String summary;

    private List<String> strengths;

    private List<String> weaknesses;

    private List<String> suggestions;

    private List<String> learningPath;

    private String markdownContent;

    private LocalDateTime createTime;
}
