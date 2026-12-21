package com.charles.interview.arena.model.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

/**
 * 用户 FSRS 记忆卡（遗忘曲线唯一状态源）
 * <p>
 * state: 0-New 1-Learning 2-Review 3-Relearning
 * stability: 稳定性 S（天），留存率降至 90% 所需天数
 * difficulty: 难度 D（1.0~10.0）
 * version: 乐观锁，条件 UPDATE 防并发竞态
 */
@Data
@TableName("user_memory_card")
public class UserMemoryCard {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long questionId;

    /** 知识点大类（取题目首个 tag） */
    private String topicTag;

    private Integer state;

    private Double stability;

    private Double difficulty;

    private Integer reps;

    private Integer lapses;

    /** 上次评级 1:Again 2:Hard 3:Good 4:Easy */
    private Integer lastRating;

    private LocalDateTime lastReviewAt;

    /** 下次应复习时间（到期扫描目标） */
    private LocalDateTime nextReviewAt;

    private Integer totalReviewSeconds;

    private Integer version;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
