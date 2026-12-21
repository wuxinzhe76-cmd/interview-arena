package com.charles.interview.arena.model.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

/**
 * 用户长期基础画像（极低频更新，读时加 Redis 缓存）
 */
@Data
@TableName("user_memory_profile")
public class UserMemoryProfile {

    @TableId(type = IdType.INPUT)
    private Long userId;

    private String targetRole;

    private String experienceLevel;

    private String answerStylePref;

    private LocalDateTime updatedAt;
}
