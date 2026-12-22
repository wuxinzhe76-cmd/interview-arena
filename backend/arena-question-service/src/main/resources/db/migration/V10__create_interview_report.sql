-- V10: 面试评估报告持久化表（与 interview_session 1:1 关联）
CREATE TABLE IF NOT EXISTS interview_report (
    id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
    session_id         BIGINT        NOT NULL COMMENT '关联面试会话 ID',
    user_id            BIGINT        NOT NULL COMMENT '面试者 ID',
    mode               TINYINT       DEFAULT 2 NOT NULL COMMENT '面试模式 1-题库 2-随机 3-JD+简历 4-简历+FSRS',
    overall_score      INT           DEFAULT 0 NOT NULL COMMENT '综合评分 0-100',
    summary            TEXT          NULL COMMENT '总体评价摘要',
    strengths_json     TEXT          NULL COMMENT '优势列表 JSON',
    weaknesses_json    TEXT          NULL COMMENT '不足/薄弱点列表 JSON',
    suggestions_json   TEXT          NULL COMMENT '改进建议列表 JSON',
    learning_path_json TEXT          NULL COMMENT '推荐学习路径 JSON',
    markdown_content   LONGTEXT      NULL COMMENT '完整 Markdown 评估报告',
    create_time        DATETIME      DEFAULT CURRENT_TIMESTAMP NOT NULL,
    update_time        DATETIME      DEFAULT CURRENT_TIMESTAMP NOT NULL ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_session_id (session_id),
    INDEX idx_user_create (user_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI 面试综合评估报告';
