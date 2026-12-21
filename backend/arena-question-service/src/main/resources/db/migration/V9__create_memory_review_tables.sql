-- 第一期模块1：学习行为记忆（FSRS 记忆卡 + 不可变流水 + 长期画像）
-- 设计来源：docs/实现笔记/09 与 FSRS 参考方案（MySQL 确定性管曲线，流水只追加）

-- 1. 记忆卡状态表（FSRS 算法唯一状态源，驱动记忆曲线与定时提醒）
CREATE TABLE IF NOT EXISTS `user_memory_card` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `user_id` BIGINT NOT NULL,
  `question_id` BIGINT NOT NULL,
  `topic_tag` VARCHAR(64) NOT NULL DEFAULT '未分类' COMMENT '知识点大类，如 Redis/JVM/并发',
  `state` TINYINT NOT NULL DEFAULT 0 COMMENT '0:New, 1:Learning, 2:Review, 3:Relearning',
  `stability` DOUBLE NOT NULL DEFAULT 0.0 COMMENT '稳定性 S（天，留存率降至90%的天数）',
  `difficulty` DOUBLE NOT NULL DEFAULT 5.0 COMMENT '难度 D（1.0~10.0）',
  `reps` INT NOT NULL DEFAULT 0 COMMENT '累计复习次数',
  `lapses` INT NOT NULL DEFAULT 0 COMMENT '遗忘/答错次数',
  `last_rating` TINYINT DEFAULT NULL COMMENT '上次评级 1:Again 2:Hard 3:Good 4:Easy',
  `last_review_at` DATETIME DEFAULT NULL,
  `next_review_at` DATETIME NOT NULL COMMENT '下次应复习时间（到期扫描目标）',
  `total_review_seconds` INT NOT NULL DEFAULT 0 COMMENT '累计复习时长（秒）',
  `version` INT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_question` (`user_id`, `question_id`),
  KEY `idx_user_due` (`user_id`, `next_review_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户FSRS记忆卡';

-- 2. 复习与答题不可变流水表（只追加，供历史回看、时长统计、MQ 幂等防重）
CREATE TABLE IF NOT EXISTS `review_attempt_log` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `attempt_id` VARCHAR(64) NOT NULL COMMENT '全局唯一幂等ID（UUID）',
  `session_id` VARCHAR(64) DEFAULT NULL COMMENT '复习会话ID（可空）',
  `user_id` BIGINT NOT NULL,
  `question_id` BIGINT NOT NULL,
  `trigger_source` VARCHAR(32) NOT NULL COMMENT 'BROWSE_TIMEOUT / MARK_MEMORIZED / SUBMIT_ANSWER / REVIEW_AGENT',
  `user_answer` TEXT COMMENT '用户提交的答案原文',
  `ai_feedback` TEXT COMMENT 'AI点评内容',
  `rating` TINYINT NOT NULL COMMENT '1:Again 2:Hard 3:Good 4:Easy',
  `duration_seconds` INT NOT NULL DEFAULT 0 COMMENT '本次答题/复习耗时（秒）',
  `stability_after` DOUBLE NOT NULL COMMENT '本次复习后的S值快照（历史曲线跳跃点）',
  `extracted_flag` TINYINT NOT NULL DEFAULT 0 COMMENT '0:待异步抽取 1:已抽取写入ES',
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_attempt_id` (`attempt_id`),
  KEY `idx_user_q_time` (`user_id`, `question_id`, `created_at`),
  KEY `idx_user_day` (`user_id`, `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='复习行为不可变流水';

-- 3. 长期画像表（极低频更新，读时加 Redis 缓存）
CREATE TABLE IF NOT EXISTS `user_memory_profile` (
  `user_id` BIGINT NOT NULL,
  `target_role` VARCHAR(64) DEFAULT 'Java后端/AI应用开发',
  `experience_level` VARCHAR(32) DEFAULT '校招应届',
  `answer_style_pref` VARCHAR(255) DEFAULT '偏重底层原理与工程落地对比',
  `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户长期基础画像';
