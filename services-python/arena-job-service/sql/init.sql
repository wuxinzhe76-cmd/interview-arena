-- arena-job-service 数据底座（db_job）
-- 服务启动时也会自动建库建表（SQLAlchemy create_all），本文件用于显式初始化 / 审阅
CREATE DATABASE IF NOT EXISTS `db_job` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE `db_job`;

-- 岗位 JD（含 LLM 结构化技能树）
CREATE TABLE IF NOT EXISTS `job_jd` (
    `id`          BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `source`      VARCHAR(32)  NOT NULL DEFAULT 'manual' COMMENT '来源: manual/crawl/api',
    `source_url`  VARCHAR(512) NULL COMMENT '采集来源 URL',
    `title`       VARCHAR(128) NOT NULL COMMENT '岗位名称',
    `company`     VARCHAR(128) NOT NULL DEFAULT '' COMMENT '公司',
    `city`        VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '城市',
    `salary_min`  INT          NULL COMMENT '月薪下限(K)',
    `salary_max`  INT          NULL COMMENT '月薪上限(K)',
    `experience`  VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '经验要求',
    `education`   VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '学历要求',
    `jd_text`     MEDIUMTEXT   NOT NULL COMMENT 'JD 原文',
    `skills_json` JSON         NULL COMMENT '技能树 [{name,level,weight}]',
    `status`      SMALLINT     NOT NULL DEFAULT 0 COMMENT '0待抽取 1就绪',
    `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    `is_delete`   SMALLINT     NOT NULL DEFAULT 0 COMMENT '逻辑删除',
    PRIMARY KEY (`id`),
    KEY `idx_city` (`city`),
    KEY `idx_status` (`status`)
) ENGINE = InnoDB COMMENT = '岗位 JD';

-- 用户简历（LLM 解析结果）
CREATE TABLE IF NOT EXISTS `user_resume` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT,
    `user_id`       BIGINT       NOT NULL COMMENT '用户 ID（网关可信头）',
    `name`          VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '简历名称',
    `raw_text`      MEDIUMTEXT   NOT NULL COMMENT '简历原文',
    `skills_json`   JSON         NULL COMMENT '技能标签 [name]',
    `projects_json` JSON         NULL COMMENT '项目经历 [{name,description,techStack}]',
    `education`     VARCHAR(64)  NOT NULL DEFAULT '',
    `years_exp`     INT          NOT NULL DEFAULT 0 COMMENT '工作年限',
    `create_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    `is_delete`     SMALLINT     NOT NULL DEFAULT 0,
    PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`)
) ENGINE = InnoDB COMMENT = '用户简历';

-- 用户锁定的目标岗位（一人一个当前目标）
CREATE TABLE IF NOT EXISTS `user_target_job` (
    `id`          BIGINT   NOT NULL AUTO_INCREMENT,
    `user_id`     BIGINT   NOT NULL,
    `job_id`      BIGINT   NOT NULL,
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user` (`user_id`)
) ENGINE = InnoDB COMMENT = '用户目标岗位';

-- 简历-JD 匹配结果（含 Gap 与面试反哺明细）
CREATE TABLE IF NOT EXISTS `job_match_result` (
    `id`          BIGINT   NOT NULL AUTO_INCREMENT,
    `user_id`     BIGINT   NOT NULL,
    `resume_id`   BIGINT   NOT NULL,
    `job_id`      BIGINT   NOT NULL,
    `match_score` FLOAT    NOT NULL DEFAULT 0 COMMENT '匹配分 0-100',
    `gap_json`    JSON     NULL COMMENT '技能 Gap [{name,weight,level}]',
    `detail_json` JSON     NULL COMMENT '覆盖明细/语义分/面试反哺',
    `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_user_job` (`user_id`, `job_id`)
) ENGINE = InnoDB COMMENT = '简历-JD 匹配结果';

-- 合规采集任务（Redis + ARQ 异步执行）
CREATE TABLE IF NOT EXISTS `crawl_task` (
    `id`            BIGINT       NOT NULL AUTO_INCREMENT,
    `user_id`       BIGINT       NOT NULL,
    `source`        VARCHAR(64)  NOT NULL DEFAULT 'public_api' COMMENT '渠道标识',
    `url`           VARCHAR(512) NOT NULL COMMENT '公开 API / 页面 URL',
    `status`        VARCHAR(16)  NOT NULL DEFAULT 'queued' COMMENT 'queued/running/success/failed',
    `result_job_id` BIGINT       NULL COMMENT '采集入库后的岗位 ID',
    `error`         VARCHAR(512) NULL,
    `create_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `update_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`),
    KEY `idx_status` (`status`)
) ENGINE = InnoDB COMMENT = '岗位采集任务';
