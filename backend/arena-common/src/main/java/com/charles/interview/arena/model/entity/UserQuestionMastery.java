package com.charles.interview.arena.model.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

/**
 * 用户题目掌握记录（用户手动标记"我学会了"）
 */
@Data
@TableName("user_question_mastery")
public class UserQuestionMastery {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long questionId;

    /** MASTERED-已掌握, REVIEWING-复习中 */
    private String status;

    /** 旧复习计数（已废弃：复习次数改以 review_attempt_log 提交答案次数为准，仅保留历史数据） */
    private Integer reviewCount;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
