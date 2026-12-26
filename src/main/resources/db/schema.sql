-- ==================== 表结构（MySQL 8.x，幂等脚本） ====================

-- 用户表
CREATE TABLE IF NOT EXISTS blog_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(50) NOT NULL UNIQUE,
    password VARCHAR(100) NOT NULL,
    nickname VARCHAR(50) NOT NULL,
    email VARCHAR(100),
    avatar VARCHAR(255) DEFAULT '/images/default-avatar.png',
    bio VARCHAR(500),
    role VARCHAR(20) DEFAULT 'USER',
    status INT DEFAULT 1,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    deleted INT DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 文章表
CREATE TABLE IF NOT EXISTS blog_article (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    title VARCHAR(200) NOT NULL,
    content LONGTEXT NOT NULL,
    summary VARCHAR(500),
    cover_image VARCHAR(255),
    author_id BIGINT NOT NULL,
    category VARCHAR(50),
    tags VARCHAR(200),
    view_count BIGINT DEFAULT 0,
    comment_count BIGINT DEFAULT 0,
    like_count BIGINT DEFAULT 0,
    favorite_count BIGINT DEFAULT 0,
    status INT DEFAULT 1,
    is_top INT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    deleted INT DEFAULT 0,
    KEY idx_article_author (author_id),
    KEY idx_article_category (category),
    KEY idx_article_create_time (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 评论表
CREATE TABLE IF NOT EXISTS blog_comment (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    article_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    parent_id BIGINT DEFAULT 0,
    reply_to_user_id BIGINT,
    content VARCHAR(1000) NOT NULL,
    like_count BIGINT DEFAULT 0,
    status INT DEFAULT 1,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    deleted INT DEFAULT 0,
    KEY idx_comment_article (article_id),
    KEY idx_comment_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 操作日志表
CREATE TABLE IF NOT EXISTS blog_operation_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT,
    username VARCHAR(50),
    module VARCHAR(100),
    operation VARCHAR(100),
    method VARCHAR(10),
    url VARCHAR(500),
    ip VARCHAR(50),
    params VARCHAR(1000),
    result VARCHAR(2000),
    duration BIGINT,
    status INT DEFAULT 1,
    error_msg VARCHAR(1000),
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    KEY idx_operation_log_time (create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ==================== 互动关系表（点赞 / 收藏 / 评论点赞） ====================
-- 说明：这三张表刻意不加 deleted 逻辑删除字段。
-- 取消点赞/收藏走物理删除，否则逻辑删除的残留行会被唯一索引挡住，导致“取消后再点赞”失败。

-- 文章点赞：唯一索引既是幂等保障，也是防刷手段
CREATE TABLE IF NOT EXISTS blog_article_like (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    article_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_like_article_user (article_id, user_id),
    KEY idx_like_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 文章收藏
CREATE TABLE IF NOT EXISTS blog_article_favorite (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    article_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_fav_article_user (article_id, user_id),
    KEY idx_fav_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 评论点赞
CREATE TABLE IF NOT EXISTS blog_comment_like (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    comment_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_comment_like_user (comment_id, user_id),
    KEY idx_comment_like_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ==================== 站内通知 ====================
-- content 存摘要快照，通知列表页无需回表关联文章/评论，避免 N+1
CREATE TABLE IF NOT EXISTS blog_notification (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL COMMENT '接收者',
    sender_id BIGINT COMMENT '触发者，SYSTEM 类型为空',
    type VARCHAR(20) NOT NULL COMMENT 'LIKE/FAVORITE/COMMENT/REPLY/MENTION/SYSTEM',
    article_id BIGINT,
    comment_id BIGINT,
    content VARCHAR(300),
    is_read TINYINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    KEY idx_notify_unread (user_id, is_read, create_time),
    KEY idx_notify_user (user_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ==================== 系统配置中心（k-v） ====================
-- 后台「配置中心」读写，兼作故障演练开关（如内存泄漏注入）。默认全部关闭。
CREATE TABLE IF NOT EXISTS blog_sys_config (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    config_key VARCHAR(100) NOT NULL UNIQUE,
    config_value VARCHAR(500),
    description VARCHAR(255),
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ==================== 访问日志（访问看板数据源） ====================
-- 每次 HTML 页面命中记一行，供「访问看板」聚合 PV/UV、趋势、时段分布、热门页、终端分布。
-- 只存聚合所需的维度（路径/IP/UA 解析结果/来源），不存任何请求体或敏感信息。
-- 刻意不做逻辑删除：日志表只增，清理走定时任务按天删除（见 ScheduledTasks）。
CREATE TABLE IF NOT EXISTS blog_visit_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    path VARCHAR(200) NOT NULL COMMENT '访问页面路径',
    page_type VARCHAR(30) COMMENT '页面分类：home/article/user/board/auth/other',
    ip VARCHAR(50) COMMENT '访客 IP（UV 去重口径）',
    user_agent VARCHAR(400) COMMENT '原始 UA（截断存储）',
    browser VARCHAR(30) COMMENT '解析出的浏览器',
    os VARCHAR(30) COMMENT '解析出的操作系统',
    device_type VARCHAR(20) COMMENT '设备类型：mobile/desktop/tablet/bot',
    referrer VARCHAR(255) COMMENT '来源页（站内/直接访问归一化处理）',
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    KEY idx_visit_time (create_time),
    KEY idx_visit_path (path),
    KEY idx_visit_type_time (page_type, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ==================== 存量库升级：blog_article 增加 favorite_count ====================
-- MySQL 8 不支持 ADD COLUMN IF NOT EXISTS，这里用 information_schema 判断 + 动态 SQL 保证幂等
SET @fav_col_exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'blog_article'
      AND COLUMN_NAME = 'favorite_count'
);
SET @fav_ddl := IF(@fav_col_exists = 0,
    'ALTER TABLE blog_article ADD COLUMN favorite_count BIGINT DEFAULT 0',
    'SELECT 1');
PREPARE fav_stmt FROM @fav_ddl;
EXECUTE fav_stmt;
DEALLOCATE PREPARE fav_stmt;

-- 文章列表按 status + is_top + create_time 排序的复合索引（原索引只有单列）
SET @idx_exists := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'blog_article'
      AND INDEX_NAME = 'idx_article_list'
);
SET @idx_ddl := IF(@idx_exists = 0,
    'ALTER TABLE blog_article ADD INDEX idx_article_list (status, is_top, create_time)',
    'SELECT 1');
PREPARE idx_stmt FROM @idx_ddl;
EXECUTE idx_stmt;
DEALLOCATE PREPARE idx_stmt;

-- ==================== 发布审批（HITL） ====================
-- MCP 只能创建 PENDING 审批单和 status=0 草稿；只有管理员批准后，
-- ApprovalService 才能以幂等键执行发布。记录保留为审计凭据，不物理删除。
CREATE TABLE IF NOT EXISTS blog_approval_request (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    applicant_id BIGINT NOT NULL,
    applicant_username VARCHAR(50) NOT NULL,
    tool_name VARCHAR(100) NOT NULL,
    params_summary VARCHAR(1000),
    params_hash CHAR(64) NOT NULL,
    article_id BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    approver_id BIGINT,
    approver_username VARCHAR(50),
    decided_at DATETIME,
    decision_comment VARCHAR(500),
    idempotency_key VARCHAR(128),
    executed_at DATETIME,
    execution_result VARCHAR(1000),
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_approval_idempotency (idempotency_key),
    KEY idx_approval_status (status),
    KEY idx_approval_applicant (applicant_id),
    KEY idx_approval_article (article_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ==================== RAG 采集与清洗（第一步：规范化文档，不含分块/向量） ====================
-- rag_document 是可重建的派生数据：源仍以 MySQL 的 blog_article 为准。
-- 只保存 status=1 且 deleted=0 的文章；文章转为草稿/逻辑删除后，对账会移除此表记录。
CREATE TABLE IF NOT EXISTS rag_document (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    source_type VARCHAR(32) NOT NULL,
    source_id BIGINT NOT NULL,
    title VARCHAR(255) NOT NULL,
    summary VARCHAR(500),
    author_id BIGINT,
    author_name VARCHAR(100),
    category VARCHAR(64) NOT NULL,
    tags_json TEXT NOT NULL,
    visibility VARCHAR(16) NOT NULL,
    source_format VARCHAR(16) NOT NULL,
    canonical_url VARCHAR(255),
    source_created_at DATETIME(6) NOT NULL,
    source_updated_at DATETIME(6) NOT NULL,
    content_hash CHAR(64) NOT NULL,
    schema_version VARCHAR(32) NOT NULL,
    blocks_json LONGTEXT NOT NULL,
    plain_text LONGTEXT NOT NULL,
    block_count INT NOT NULL,
    indexed_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_rag_document_source (source_type, source_id),
    KEY idx_rag_document_visibility (visibility, category)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 每次全量/增量同步的审计汇总；失败文章不会阻塞其他文章，但会让本次状态为 PARTIAL。
CREATE TABLE IF NOT EXISTS rag_ingestion_run (
    run_id CHAR(36) PRIMARY KEY,
    mode VARCHAR(24) NOT NULL,
    status VARCHAR(16) NOT NULL,
    started_at DATETIME(6) NOT NULL,
    finished_at DATETIME(6),
    scanned_count INT NOT NULL DEFAULT 0,
    created_count INT NOT NULL DEFAULT 0,
    updated_count INT NOT NULL DEFAULT 0,
    skipped_count INT NOT NULL DEFAULT 0,
    removed_count INT NOT NULL DEFAULT 0,
    failed_count INT NOT NULL DEFAULT 0,
    error_message VARCHAR(1000),
    KEY idx_rag_ingestion_run_started (started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 增量游标只保存源库本地时间（与 blog_article.update_time 同一时钟），不存 UTC，避免时区漂移。
CREATE TABLE IF NOT EXISTS rag_ingestion_checkpoint (
    pipeline_key VARCHAR(64) PRIMARY KEY,
    last_source_updated_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 第二步：把 rag_document 切成可检索的片段。chunk 是 rag_document 的派生数据，
-- 文章下架/删除时随 rag_document 一并删除，因而不会参与后续检索。
CREATE TABLE IF NOT EXISTS rag_chunk (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    document_id BIGINT NOT NULL,
    source_type VARCHAR(32) NOT NULL,
    source_id BIGINT NOT NULL,
    chunk_index INT NOT NULL,
    title VARCHAR(255) NOT NULL,
    heading_path VARCHAR(1000) NOT NULL DEFAULT '',
    chunk_text LONGTEXT NOT NULL,
    char_count INT NOT NULL,
    content_hash CHAR(64) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_rag_chunk_document_index (document_id, chunk_index),
    KEY idx_rag_chunk_source (source_type, source_id),
    CONSTRAINT fk_rag_chunk_document FOREIGN KEY (document_id)
        REFERENCES rag_document(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 第三步：向量与模型绑定。当前使用 JSON 向量 + Java 余弦相似度，不依赖 pgvector；
-- 以后换向量库只需替换 RagChunkRepository 的检索实现，chunk/业务表不用改。
CREATE TABLE IF NOT EXISTS rag_chunk_embedding (
    chunk_id BIGINT NOT NULL PRIMARY KEY,
    model VARCHAR(128) NOT NULL,
    dimension INT NOT NULL,
    vector_json LONGTEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    KEY idx_rag_embedding_model (model),
    CONSTRAINT fk_rag_embedding_chunk FOREIGN KEY (chunk_id)
        REFERENCES rag_chunk(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- RAG 问答日志：单独建表，不与 blog_operation_log 的通用参数/返回值混在一起。
-- 问题、回答预览、错误只保存截断后的 AES-256-GCM 密文；会话标识只保存 HMAC 摘要；
-- 其余列是排查、耗时统计需要的关键元数据。不保存完整 prompt、检索上下文或完整回答。
CREATE TABLE IF NOT EXISTS rag_qa_log (
    id BIGINT NOT NULL AUTO_INCREMENT,
    request_id VARCHAR(64) NOT NULL,
    user_id BIGINT NULL,
    conversation_hash CHAR(64) NULL,
    endpoint VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    latency_ms BIGINT NOT NULL DEFAULT 0,
    first_token_ms BIGINT NULL,
    question_chars INT NOT NULL DEFAULT 0,
    answer_chars INT NOT NULL DEFAULT 0,
    retrieved_count INT NOT NULL DEFAULT 0,
    source_ids VARCHAR(255) NULL,
    top_score DOUBLE NULL,
    retrieval_degraded TINYINT(1) NOT NULL DEFAULT 0,
    question_cipher TEXT NULL,
    answer_cipher TEXT NULL,
    error_cipher TEXT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_rag_qa_log_created (created_at),
    KEY idx_rag_qa_log_user (user_id, created_at),
    KEY idx_rag_qa_log_request (request_id),
    KEY idx_rag_qa_log_status (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
