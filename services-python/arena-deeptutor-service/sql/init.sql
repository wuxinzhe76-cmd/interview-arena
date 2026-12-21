-- arena-deeptutor-service 数据底座（db_tutor）
-- 服务启动时也会自动建库建表（SQLAlchemy create_all），本文件用于显式初始化 / 审阅
CREATE DATABASE IF NOT EXISTS `db_tutor` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `db_tutor`;

-- 开源学习资料文档（分块向量入 ES learning_doc）
CREATE TABLE IF NOT EXISTS `learning_doc` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT,
    `topic`       VARCHAR(64)  NOT NULL DEFAULT '通用' COMMENT '主题: Java/Python/Spring Cloud/AI大模型...',
    `title`       VARCHAR(256) NOT NULL,
    `source_url`  VARCHAR(512) NULL COMMENT '开源资料出处',
    `content`     MEDIUMTEXT   NOT NULL,
    `tags_json`   JSON         NULL COMMENT '知识点标签',
    `chunk_count` INT          NOT NULL DEFAULT 0,
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    `is_delete`   SMALLINT     NOT NULL DEFAULT 0,
    PRIMARY KEY (`id`),
    KEY `idx_topic` (`topic`)
) ENGINE = InnoDB COMMENT = '学习文档';

-- 知识图谱节点
CREATE TABLE IF NOT EXISTS `knowledge_node` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT,
    `topic`       VARCHAR(64)  NOT NULL,
    `name`        VARCHAR(128) NOT NULL COMMENT '知识点名',
    `description` TEXT         NULL,
    `parent_id`   BIGINT       NULL COMMENT '父知识点（层级）',
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_topic_name` (`topic`, `name`)
) ENGINE = InnoDB COMMENT = '知识图谱节点';

-- 知识图谱边（先修 / 关联）
CREATE TABLE IF NOT EXISTS `knowledge_edge` (
    `id`        BIGINT      NOT NULL AUTO_INCREMENT,
    `topic`     VARCHAR(64) NOT NULL,
    `from_node` BIGINT      NOT NULL,
    `to_node`   BIGINT      NOT NULL,
    `relation`  VARCHAR(32) NOT NULL DEFAULT 'related' COMMENT 'prerequisite/related',
    PRIMARY KEY (`id`),
    KEY `idx_topic` (`topic`)
) ENGINE = InnoDB COMMENT = '知识图谱边';

-- JD Gap 分析报告
CREATE TABLE IF NOT EXISTS `gap_report` (
    `id`           BIGINT   NOT NULL AUTO_INCREMENT,
    `user_id`      BIGINT   NOT NULL,
    `job_id`       BIGINT   NOT NULL DEFAULT 0,
    `gap_json`     JSON     NULL COMMENT 'Gap 技能 [{name,weight,level,reason}]',
    `covered_json` JSON     NULL COMMENT '已覆盖技能 [name]',
    `score`        FLOAT    NOT NULL DEFAULT 0 COMMENT '加权覆盖率 0-100',
    `create_time`  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`)
) ENGINE = InnoDB COMMENT = 'JD Gap 分析';

-- 定制学习路径
CREATE TABLE IF NOT EXISTS `learning_path` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT,
    `user_id`       BIGINT       NOT NULL,
    `job_id`        BIGINT       NOT NULL DEFAULT 0,
    `gap_report_id` BIGINT       NULL,
    `title`         VARCHAR(256) NOT NULL DEFAULT '',
    `status`        VARCHAR(16)  NOT NULL DEFAULT 'active' COMMENT 'active/completed/superseded',
    `create_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_user_status` (`user_id`, `status`)
) ENGINE = InnoDB COMMENT = '学习路径';

-- 学习路径条目（学完发 Kafka arena.tutor.knowledge.learned）
CREATE TABLE IF NOT EXISTS `learning_path_item` (
    `id`              BIGINT       NOT NULL AUTO_INCREMENT,
    `path_id`         BIGINT       NOT NULL,
    `seq`             INT          NOT NULL DEFAULT 0,
    `knowledge_point` VARCHAR(128) NOT NULL,
    `topic`           VARCHAR(64)  NOT NULL DEFAULT '通用',
    `reason`          VARCHAR(256) NOT NULL DEFAULT '' COMMENT '为什么学（Gap/面试反哺）',
    `status`          VARCHAR(16)  NOT NULL DEFAULT 'pending' COMMENT 'pending/learning/learned',
    `score`           FLOAT        NULL COMMENT '结业测验分',
    `learned_at`      DATETIME     NULL,
    PRIMARY KEY (`id`),
    KEY `idx_path` (`path_id`)
) ENGINE = InnoDB COMMENT = '学习路径条目';

-- LangGraph 学习会话（state_json 保存图状态，支持多轮补弱循环）
CREATE TABLE IF NOT EXISTS `tutor_session` (
    `id`              VARCHAR(32)  NOT NULL COMMENT 'uuid hex',
    `user_id`         BIGINT       NOT NULL,
    `path_item_id`    BIGINT       NULL,
    `knowledge_point` VARCHAR(128) NOT NULL,
    `topic`           VARCHAR(64)  NOT NULL DEFAULT '通用',
    `status`          VARCHAR(16)  NOT NULL DEFAULT 'active' COMMENT 'active/completed',
    `rounds`          INT          NOT NULL DEFAULT 0,
    `state_json`      JSON         NULL COMMENT 'LangGraph LessonState',
    `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`)
) ENGINE = InnoDB COMMENT = '学习会话';

-- 会话消息（精讲 / 提问 / 回答 / 点评）
CREATE TABLE IF NOT EXISTS `tutor_message` (
    `id`          BIGINT      NOT NULL AUTO_INCREMENT,
    `session_id`  VARCHAR(32) NOT NULL,
    `role`        VARCHAR(16) NOT NULL COMMENT 'user/assistant',
    `content`     MEDIUMTEXT  NOT NULL,
    `create_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_session` (`session_id`)
) ENGINE = InnoDB COMMENT = '会话消息';
