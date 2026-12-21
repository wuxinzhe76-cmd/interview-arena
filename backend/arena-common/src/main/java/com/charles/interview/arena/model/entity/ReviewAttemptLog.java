package com.charles.interview.arena.model.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

/**
 * 复习行为不可变流水（只追加不改写）
 * <p>
 * 用途：前端历史回看、时长/得分统计、MQ 抽取幂等防重（attempt_id 唯一键）、
 * 未来 SFT 轨迹采集的数据口子。
 */
@Data
@TableName("review_attempt_log")
public class ReviewAttemptLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 全局唯一幂等 ID（UUID） */
    private String attemptId;

    private String sessionId;

    private Long userId;

    private Long questionId;

    /** BROWSE_TIMEOUT / MARK_MEMORIZED / SUBMIT_ANSWER / REVIEW_AGENT */
    private String triggerSource;

    private String userAnswer;

    private String aiFeedback;

    /** 1:Again 2:Hard 3:Good 4:Easy */
    private Integer rating;

    private Integer durationSeconds;

    /** 本次复习后的 S 值快照（画历史曲线跳跃点） */
    private Double stabilityAfter;

    /** 0:待异步抽取 1:已抽取写入ES */
    private Integer extractedFlag;

    private LocalDateTime createdAt;
}
