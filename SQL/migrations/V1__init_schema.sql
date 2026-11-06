-- ============================================================================
-- 智审合同（Contract Review Agent）MySQL 数据库
-- V1：初始化表结构
--
-- 适用环境：MySQL 8.0.26+ / InnoDB / utf8mb4
--
-- 全局约定：
--   1. 时间统一按 UTC 存储（DATETIME(3)），应用层负责本地时区展示。
--   2. 业务主键使用 UUID，统一 CHAR(36) ASCII 二进制排序，避免大小写歧义。
--   3. SHA-256 摘要统一 CHAR(64) ASCII；摘要值十六进制小写。
--   4. 金额、费用使用“微单位”BIGINT，1 元 = 1,000,000 微单位；未知费用不得写 0。
--   5. 业务事实以 MySQL 为准；Chroma / Redis / SQLite 均不是业务事实库。
--   6. 首版不定义删除策略，业务表外键统一 RESTRICT，禁止级联删除审计数据。
--   7. 表名、列名使用 snake_case；枚举值使用大写常量。
-- ============================================================================

SET NAMES utf8mb4;
SET time_zone = '+00:00';

-- ----------------------------------------------------------------------------
-- 1. 模型配置（参考数据）
-- ----------------------------------------------------------------------------
CREATE TABLE model_profile (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    profile_code          VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider              ENUM('QWEN','DEEPSEEK','OFFLINE_DUMMY','OTHER') NOT NULL,
    model_name            VARCHAR(128) NOT NULL,
    model_version         VARCHAR(64) NULL,
    mode                  ENUM('LIVE','OFFLINE_DUMMY') NOT NULL,
    is_enabled            TINYINT(1) NOT NULL DEFAULT 0,
    is_paid               TINYINT(1) NOT NULL DEFAULT 0,
    input_price_micro_per_million  BIGINT UNSIGNED NULL,
    output_price_micro_per_million BIGINT UNSIGNED NULL,
    currency              CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NULL,
    notes                 VARCHAR(1000) NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_model_profile_code (profile_code),
    CONSTRAINT chk_mp_enabled CHECK (is_enabled IN (0,1)),
    CONSTRAINT chk_mp_paid CHECK (is_paid IN (0,1)),
    CONSTRAINT chk_mp_price CHECK (
        (input_price_micro_per_million IS NULL AND output_price_micro_per_million IS NULL AND currency IS NULL)
        OR (input_price_micro_per_million IS NOT NULL AND output_price_micro_per_million IS NOT NULL AND currency IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='模型配置：真实模型与离线替身；价格未知时留空，不写 0';

-- ----------------------------------------------------------------------------
-- 2. 审查规则版本与五项规则
-- ----------------------------------------------------------------------------
CREATE TABLE review_rule_version (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_label         VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scope                 VARCHAR(1000) NOT NULL,
    content_sha256        CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status                ENUM('DRAFT','ACTIVE','RETIRED') NOT NULL DEFAULT 'DRAFT',
    created_by            VARCHAR(128) NOT NULL DEFAULT 'system',
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    activated_at          DATETIME(3) NULL,
    retired_at            DATETIME(3) NULL,
    -- 仅允许一个 ACTIVE 版本；非 ACTIVE 时生成 NULL，唯一索引允许多个 NULL。
    is_active             TINYINT GENERATED ALWAYS AS (IF(status = 'ACTIVE', 1, NULL)) STORED,
    PRIMARY KEY (id),
    UNIQUE KEY uk_rrv_version_label (version_label),
    UNIQUE KEY uk_rrv_single_active (is_active),
    CONSTRAINT chk_rrv_active_time CHECK (status <> 'ACTIVE' OR activated_at IS NOT NULL),
    CONSTRAINT chk_rrv_hash CHECK (CHAR_LENGTH(content_sha256) = 64)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='审查规则版本：规则文本变更必须形成新版本，运行中任务固定原版本';

CREATE TABLE review_rule (
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    rule_version_id       CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_id               ENUM('PAYMENT','DELIVERY','ACCEPTANCE','IP','LIABILITY') NOT NULL,
    rule_name             VARCHAR(64) NOT NULL,
    check_text            TEXT NOT NULL,
    boundary_text         TEXT NOT NULL,
    revision_text         TEXT NOT NULL,
    seq_no                TINYINT UNSIGNED NOT NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_rr_version_rule (rule_version_id, rule_id),
    UNIQUE KEY uk_rr_version_seq (rule_version_id, seq_no),
    CONSTRAINT chk_rr_seq CHECK (seq_no BETWEEN 1 AND 5),
    CONSTRAINT fk_rr_version FOREIGN KEY (rule_version_id)
        REFERENCES review_rule_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='五项商业审查规则；每个规则版本必须恰好包含五项';

-- ----------------------------------------------------------------------------
-- 3. 官方来源登记与知识资料
-- ----------------------------------------------------------------------------
CREATE TABLE official_source_registry (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_code           VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name                  VARCHAR(255) NOT NULL,
    domain                VARCHAR(255) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL,
    base_url              VARCHAR(1000) NOT NULL,
    allowed_path_pattern  VARCHAR(500) NULL,
    issuing_authority     VARCHAR(255) NULL,
    is_enabled            TINYINT(1) NOT NULL DEFAULT 0,
    check_interval_hours  SMALLINT UNSIGNED NOT NULL DEFAULT 24,
    last_checked_at       DATETIME(3) NULL,
    last_success_at       DATETIME(3) NULL,
    last_error            VARCHAR(1000) NULL,
    notes                 VARCHAR(1000) NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_osr_source_code (source_code),
    UNIQUE KEY uk_osr_domain (domain),
    CONSTRAINT chk_osr_enabled CHECK (is_enabled IN (0,1)),
    CONSTRAINT chk_osr_interval CHECK (check_interval_hours >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='允许检查的官方来源登记表；默认关闭，只检查登记集合';

CREATE TABLE knowledge_source (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_code           VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    title                 VARCHAR(500) NOT NULL,
    source_type           ENUM('LAW','ADMINISTRATIVE_REGULATION','JUDICIAL_INTERPRETATION',
                               'COMMERCIAL_HANDBOOK','OFFICIAL_GUIDE','OTHER') NOT NULL,
    issuing_authority     VARCHAR(255) NULL,
    jurisdiction          VARCHAR(64) NOT NULL DEFAULT '中国大陆',
    official_source_id    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    official_url          VARCHAR(1000) NULL,
    source_origin         ENUM('OFFICIAL_SITE','MANUAL_IMPORT','LEGAL_MCP','WEB_SEARCH','SELF_AUTHORED') NOT NULL,
    storage_permission_note VARCHAR(1000) NULL,
    is_registered_official TINYINT(1) NOT NULL DEFAULT 0,
    is_enabled            TINYINT(1) NOT NULL DEFAULT 1,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_ks_source_code (source_code),
    KEY idx_ks_type_enabled (source_type, is_enabled),
    KEY idx_ks_official_source (official_source_id),
    CONSTRAINT chk_ks_registered CHECK (is_registered_official IN (0,1)),
    CONSTRAINT chk_ks_enabled CHECK (is_enabled IN (0,1)),
    CONSTRAINT fk_ks_official_source FOREIGN KEY (official_source_id)
        REFERENCES official_source_registry(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='知识资料来源（法规、司法解释、商业手册等），不是具体版本';

CREATE TABLE knowledge_base_version (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_label         VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status                ENUM('DRAFT','BUILDING','VALIDATED','ACTIVE','RETIRED','FAILED') NOT NULL DEFAULT 'DRAFT',
    embedding_model       VARCHAR(128) NOT NULL,
    embedding_model_version VARCHAR(64) NOT NULL,
    chunk_config          JSON NOT NULL,
    retrieval_config      JSON NOT NULL,
    snapshot_count        INT UNSIGNED NOT NULL DEFAULT 0,
    chunk_count           INT UNSIGNED NOT NULL DEFAULT 0,
    chroma_collection     VARCHAR(128) NULL,
    index_built_at        DATETIME(3) NULL,
    validation_status     ENUM('NOT_RUN','PASSED','FAILED') NOT NULL DEFAULT 'NOT_RUN',
    validation_details    JSON NULL,
    activated_at          DATETIME(3) NULL,
    activated_by          VARCHAR(128) NULL,
    retired_at            DATETIME(3) NULL,
    failure_reason        VARCHAR(1000) NULL,
    created_by            VARCHAR(128) NOT NULL DEFAULT 'system',
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    -- 仅允许一个 ACTIVE 知识库版本。
    is_active             TINYINT GENERATED ALWAYS AS (IF(status = 'ACTIVE', 1, NULL)) STORED,
    PRIMARY KEY (id),
    UNIQUE KEY uk_kbv_version_label (version_label),
    UNIQUE KEY uk_kbv_single_active (is_active),
    CONSTRAINT chk_kbv_counts CHECK (snapshot_count >= 0 AND chunk_count >= 0),
    CONSTRAINT chk_kbv_active_guard CHECK (
        status <> 'ACTIVE'
        OR (validation_status = 'PASSED' AND index_built_at IS NOT NULL AND activated_at IS NOT NULL)
    ),
    CONSTRAINT chk_kbv_failed_reason CHECK (status <> 'FAILED' OR failure_reason IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='知识库版本：资料快照集合 + 索引配置；新索引验证通过后才能切换 ACTIVE';

-- ----------------------------------------------------------------------------
-- 4. 预算账户
-- ----------------------------------------------------------------------------
CREATE TABLE budget_account (
    id                    TINYINT UNSIGNED NOT NULL DEFAULT 1,
    currency              CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'CNY',
    budget_limit_micro    BIGINT UNSIGNED NULL,
    reserved_micro        BIGINT UNSIGNED NOT NULL DEFAULT 0,
    spent_micro           BIGINT UNSIGNED NOT NULL DEFAULT 0,
    unknown_cost_calls    INT UNSIGNED NOT NULL DEFAULT 0,
    updated_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    CONSTRAINT chk_ba_singleton CHECK (id = 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='本机单用户预算账户；预算上限未知时留空，未知费用单独计数';

-- ----------------------------------------------------------------------------
-- 5. 合同、合同版本、文档块与确认记录
-- ----------------------------------------------------------------------------
CREATE TABLE contract (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    title                 VARCHAR(255) NOT NULL,
    contract_type         VARCHAR(64) NOT NULL DEFAULT '技术服务合同',
    description           VARCHAR(1000) NULL,
    status                ENUM('ACTIVE','ARCHIVED') NOT NULL DEFAULT 'ACTIVE',
    current_version_id    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_contract_status (status, updated_at),
    CONSTRAINT chk_contract_status CHECK (status IN ('ACTIVE','ARCHIVED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='合同逻辑对象；current_version_id 在版本创建后回填';

CREATE TABLE contract_version (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_id           CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_no            INT UNSIGNED NOT NULL,
    parent_version_id     CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    source_kind           ENUM('FILE','PASTED_TEXT') NOT NULL,
    source_format         ENUM('DOCX','PDF','TEXT') NOT NULL,
    extracted_text        MEDIUMTEXT NOT NULL,
    text_sha256           CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    text_char_count       INT UNSIGNED NOT NULL,
    parser_name           VARCHAR(64) NOT NULL,
    parser_version        VARCHAR(64) NOT NULL,
    normalization_version VARCHAR(64) NOT NULL,
    page_count            INT UNSIGNED NULL,
    extraction_warnings   JSON NULL,
    created_by_run_id     CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_by_decision_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_cv_contract_version (contract_id, version_no),
    KEY idx_cv_contract_created (contract_id, created_at),
    KEY idx_cv_text_sha (text_sha256),
    KEY idx_cv_parent (parent_version_id),
    KEY idx_cv_created_run (created_by_run_id),
    KEY idx_cv_created_decision (created_by_decision_id),
    CONSTRAINT chk_cv_version_no CHECK (version_no >= 1),
    CONSTRAINT chk_cv_text_count CHECK (text_char_count >= 0),
    CONSTRAINT chk_cv_source_kind CHECK (
        (source_kind = 'FILE' AND source_format IN ('DOCX','PDF'))
        OR (source_kind = 'PASTED_TEXT' AND source_format = 'TEXT')
    ),
    CONSTRAINT fk_cv_contract FOREIGN KEY (contract_id)
        REFERENCES contract(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_cv_parent FOREIGN KEY (parent_version_id)
        REFERENCES contract_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='合同版本：正文摘要与提取正文；原文件/逐字快照见 contract_version_source';

CREATE TABLE contract_version_source (
    contract_version_id   CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_kind           ENUM('FILE','PASTED_TEXT') NOT NULL,
    original_filename     VARCHAR(255) NULL,
    original_mime         VARCHAR(127) NULL,
    original_size_bytes   BIGINT UNSIGNED NULL,
    original_sha256       CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    original_content      LONGBLOB NULL,
    raw_text_snapshot     LONGTEXT NULL,
    raw_text_sha256       CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    captured_at           DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (contract_version_id),
    CONSTRAINT chk_cvs_payload CHECK (
        (source_kind = 'FILE'
            AND original_filename IS NOT NULL
            AND original_size_bytes IS NOT NULL
            AND original_sha256 IS NOT NULL)
        OR (source_kind = 'PASTED_TEXT'
            AND raw_text_sha256 IS NOT NULL)
    ),
    CONSTRAINT fk_cvs_version FOREIGN KEY (contract_version_id)
        REFERENCES contract_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='合同版本原始输入：文件原文件或粘贴文本逐字快照；摘要语义独立于正文摘要';

CREATE TABLE contract_block (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_version_id   CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    block_id              VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    seq_no                INT UNSIGNED NOT NULL,
    block_type            ENUM('PARAGRAPH','HEADING','TABLE_CELL','OTHER') NOT NULL DEFAULT 'PARAGRAPH',
    text                  MEDIUMTEXT NOT NULL,
    char_count            INT UNSIGNED NOT NULL,
    locator_type          ENUM('PDF_PAGE','DOCX_BODY','DOCX_TABLE','PASTED_TEXT','OTHER') NOT NULL,
    pdf_page_no           INT UNSIGNED NULL,
    pdf_block_no          INT UNSIGNED NULL,
    docx_paragraph_no     INT UNSIGNED NULL,
    docx_table_no         INT UNSIGNED NULL,
    docx_row_no           INT UNSIGNED NULL,
    docx_cell_no          INT UNSIGNED NULL,
    paste_paragraph_no    INT UNSIGNED NULL,
    paste_block_no        INT UNSIGNED NULL,
    locator_json          JSON NOT NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_cb_version_block (contract_version_id, block_id),
    UNIQUE KEY uk_cb_version_seq (contract_version_id, seq_no),
    KEY idx_cb_version_seq (contract_version_id, seq_no),
    CONSTRAINT chk_cb_seq CHECK (seq_no >= 1),
    CONSTRAINT chk_cb_char_count CHECK (char_count = CHAR_LENGTH(text)),
    CONSTRAINT fk_cb_version FOREIGN KEY (contract_version_id)
        REFERENCES contract_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='固定文档块：块 ID、文本、顺序、来源位置；空块允许保留';

CREATE TABLE contract_version_confirmation (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_version_id   CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    confirmation_type     ENUM('CONTENT','PARTY') NOT NULL,
    party_name            VARCHAR(255) NULL,
    party_role            ENUM('SERVICE_PROVIDER','SERVICE_CLIENT','OTHER') NULL,
    party_role_note       VARCHAR(255) NULL,
    confirmed_by          VARCHAR(128) NOT NULL,
    confirmed_at          DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    note                  VARCHAR(500) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_cvc_version_type (contract_version_id, confirmation_type),
    CONSTRAINT chk_cvc_payload CHECK (
        (confirmation_type = 'CONTENT' AND party_name IS NULL AND party_role IS NULL)
        OR (confirmation_type = 'PARTY' AND party_name IS NOT NULL AND party_role IS NOT NULL)
    ),
    CONSTRAINT fk_cvc_version FOREIGN KEY (contract_version_id)
        REFERENCES contract_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='正文确认与主体确认：绑定合同版本，不默认甲乙方为我方';

-- ----------------------------------------------------------------------------
-- 6. 知识资料快照、快照审核、知识块与版本成员
-- ----------------------------------------------------------------------------
CREATE TABLE knowledge_snapshot (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_id             CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    revision_no           INT UNSIGNED NOT NULL,
    version_label         VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    title                 VARCHAR(500) NOT NULL,
    content               LONGTEXT NOT NULL,
    content_sha256        CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_url            VARCHAR(1000) NULL,
    fetched_at            DATETIME(3) NOT NULL,
    obtained_via          ENUM('MANUAL_IMPORT','OFFICIAL_CHECK','LEGAL_MCP','WEB_SEARCH','SELF_AUTHORED') NOT NULL,
    publish_status        ENUM('PENDING_VERIFICATION','PENDING_REVIEW','PUBLISHED','REJECTED') NOT NULL
                          DEFAULT 'PENDING_VERIFICATION',
    legal_effect_status   ENUM('IN_FORCE','REPEALED','UNKNOWN') NOT NULL DEFAULT 'UNKNOWN',
    legal_effect_source   VARCHAR(1000) NULL,
    issuing_authority     VARCHAR(255) NULL,
    issue_date            DATE NULL,
    effective_date        DATE NULL,
    verified_at           DATETIME(3) NULL,
    verified_by           VARCHAR(128) NULL,
    published_at          DATETIME(3) NULL,
    published_kb_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    rejected_at           DATETIME(3) NULL,
    rejected_by           VARCHAR(128) NULL,
    rejection_reason      VARCHAR(1000) NULL,
    supersedes_snapshot_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_ksn_source_revision (source_id, revision_no),
    KEY idx_ksn_source_content (source_id, content_sha256),
    KEY idx_ksn_publish_status (publish_status, fetched_at),
    KEY idx_ksn_published_version (published_kb_version_id),
    KEY idx_ksn_supersedes (supersedes_snapshot_id),
    CONSTRAINT chk_ksn_effect_source CHECK (
        legal_effect_status = 'UNKNOWN' OR legal_effect_source IS NOT NULL
    ),
    CONSTRAINT chk_ksn_published CHECK (
        publish_status <> 'PUBLISHED'
        OR (published_at IS NOT NULL AND published_kb_version_id IS NOT NULL AND verified_at IS NOT NULL)
    ),
    CONSTRAINT chk_ksn_rejected CHECK (
        publish_status <> 'REJECTED'
        OR (rejected_at IS NOT NULL AND rejection_reason IS NOT NULL)
    ),
    CONSTRAINT fk_ksn_source FOREIGN KEY (source_id)
        REFERENCES knowledge_source(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_ksn_published_version FOREIGN KEY (published_kb_version_id)
        REFERENCES knowledge_base_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_ksn_supersedes FOREIGN KEY (supersedes_snapshot_id)
        REFERENCES knowledge_snapshot(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='知识资料快照：发布状态与法律效力状态正交；已发布后不可原地修改';

CREATE TABLE official_source_check (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    official_source_id    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    knowledge_source_id   CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    checked_url           VARCHAR(1000) NULL,
    checked_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    status                ENUM('NO_CHANGE','CHANGED','FAILED') NOT NULL,
    http_status           SMALLINT UNSIGNED NULL,
    content_sha256        CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    previous_content_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    snapshot_id           CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    error_message         VARCHAR(1000) NULL,
    elapsed_ms            INT UNSIGNED NULL,
    PRIMARY KEY (id),
    KEY idx_osc_source_time (official_source_id, checked_at),
    KEY idx_osc_snapshot (snapshot_id),
    CONSTRAINT chk_osc_changed CHECK (status <> 'CHANGED' OR snapshot_id IS NOT NULL),
    CONSTRAINT chk_osc_failed CHECK (status <> 'FAILED' OR error_message IS NOT NULL),
    CONSTRAINT fk_osc_official_source FOREIGN KEY (official_source_id)
        REFERENCES official_source_registry(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_osc_knowledge_source FOREIGN KEY (knowledge_source_id)
        REFERENCES knowledge_source(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_osc_snapshot FOREIGN KEY (snapshot_id)
        REFERENCES knowledge_snapshot(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='官方来源定期检查记录；变化先生成待审核快照，失败保留旧版本';

CREATE TABLE knowledge_snapshot_review (
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    snapshot_id           CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action                ENUM('SUBMIT_VERIFICATION','APPROVE','REJECT') NOT NULL,
    from_status           ENUM('PENDING_VERIFICATION','PENDING_REVIEW','PUBLISHED','REJECTED') NOT NULL,
    to_status             ENUM('PENDING_VERIFICATION','PENDING_REVIEW','PUBLISHED','REJECTED') NOT NULL,
    operator              VARCHAR(128) NOT NULL,
    reason                VARCHAR(1000) NULL,
    snapshot_content_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_check_id       CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    reviewed_at           DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_ksr_snapshot_time (snapshot_id, reviewed_at),
    KEY idx_ksr_source_check (source_check_id),
    CONSTRAINT chk_ksr_transition CHECK (
        (action = 'SUBMIT_VERIFICATION'
            AND from_status = 'PENDING_VERIFICATION' AND to_status = 'PENDING_REVIEW')
        OR (action = 'APPROVE'
            AND from_status = 'PENDING_REVIEW' AND to_status = 'PUBLISHED')
        OR (action = 'REJECT'
            AND from_status IN ('PENDING_VERIFICATION','PENDING_REVIEW') AND to_status = 'REJECTED')
    ),
    CONSTRAINT fk_ksr_snapshot FOREIGN KEY (snapshot_id)
        REFERENCES knowledge_snapshot(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_ksr_source_check FOREIGN KEY (source_check_id)
        REFERENCES official_source_check(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='资料审核与拒绝记录；保留核验人、时间、原因和状态迁移';

CREATE TABLE knowledge_chunk (
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    snapshot_id           CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    chunk_id              VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    article_no            VARCHAR(64) NULL,
    seq_no                INT UNSIGNED NOT NULL,
    chunk_type            ENUM('ARTICLE','SECTION','PARAGRAPH','HANDBOOK_ITEM') NOT NULL DEFAULT 'ARTICLE',
    text                  MEDIUMTEXT NOT NULL,
    char_start            INT UNSIGNED NOT NULL,
    char_end              INT UNSIGNED NOT NULL,
    token_count           INT UNSIGNED NULL,
    content_sha256        CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    locator_json          JSON NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_kc_snapshot_chunk (snapshot_id, chunk_id),
    UNIQUE KEY uk_kc_snapshot_seq (snapshot_id, seq_no),
    KEY idx_kc_snapshot_seq (snapshot_id, seq_no),
    CONSTRAINT chk_kc_seq CHECK (seq_no >= 1),
    CONSTRAINT chk_kc_offsets CHECK (char_start <= char_end),
    CONSTRAINT fk_kc_snapshot FOREIGN KEY (snapshot_id)
        REFERENCES knowledge_snapshot(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='从资料快照切分出的条文/段落块；Chroma 索引可据此重建';

CREATE TABLE knowledge_base_version_item (
    kb_version_id         CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    snapshot_id           CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    snapshot_content_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    included_at           DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (kb_version_id, snapshot_id),
    KEY idx_kbvi_snapshot (snapshot_id),
    CONSTRAINT fk_kbvi_version FOREIGN KEY (kb_version_id)
        REFERENCES knowledge_base_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_kbvi_snapshot FOREIGN KEY (snapshot_id)
        REFERENCES knowledge_snapshot(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='知识库版本成员快照；成员必须为已发布快照，内容摘要随版本冻结';

-- ----------------------------------------------------------------------------
-- 7. 合同导出记录
-- ----------------------------------------------------------------------------
CREATE TABLE contract_export (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_version_id   CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    file_name             VARCHAR(255) NOT NULL,
    file_sha256           CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    file_size_bytes       BIGINT UNSIGNED NOT NULL,
    storage_path          VARCHAR(1000) NULL,
    exported_by           VARCHAR(128) NOT NULL,
    exported_at           DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    expected_text_sha256  CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    verified_text_sha256  CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    verification_status   ENUM('PENDING','PASSED','FAILED') NOT NULL DEFAULT 'PENDING',
    verification_details  JSON NULL,
    verified_at           DATETIME(3) NULL,
    PRIMARY KEY (id),
    KEY idx_ce_version_time (contract_version_id, exported_at),
    KEY idx_ce_status (verification_status, exported_at),
    CONSTRAINT chk_ce_verified CHECK (
        verification_status <> 'PASSED'
        OR (verified_text_sha256 = expected_text_sha256 AND verified_at IS NOT NULL)
    ),
    CONSTRAINT fk_ce_version FOREIGN KEY (contract_version_id)
        REFERENCES contract_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='DOCX 导出与逐块一致性校验记录；不一致不得标记 PASSED';

-- ----------------------------------------------------------------------------
-- 8. Agent 任务、状态历史与类型子表
-- ----------------------------------------------------------------------------
CREATE TABLE agent_run (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    run_type              ENUM('REVIEW','QUESTION') NOT NULL,
    status                ENUM('QUEUED','RUNNING','AWAITING_APPROVAL','COMPLETED','FAILED','PENDING') NOT NULL
                          DEFAULT 'QUEUED',
    mode                  ENUM('OFFLINE','LIVE','BASELINE') NOT NULL DEFAULT 'OFFLINE',
    contract_version_id   CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    knowledge_base_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    review_rule_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    model_profile_id      CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    model_identifier      VARCHAR(255) NOT NULL,
    query_date            DATE NOT NULL,
    request_sha256        CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    checkpoint_ref        VARCHAR(255) NULL,
    queue_position        INT UNSIGNED NULL,
    model_rounds          TINYINT UNSIGNED NOT NULL DEFAULT 0,
    tool_calls            SMALLINT UNSIGNED NOT NULL DEFAULT 0,
    structure_retries     TINYINT UNSIGNED NOT NULL DEFAULT 0,
    mcp_search_count      TINYINT UNSIGNED NOT NULL DEFAULT 0,
    web_search_count      TINYINT UNSIGNED NOT NULL DEFAULT 0,
    mcp_fetch_count       TINYINT UNSIGNED NOT NULL DEFAULT 0,
    web_fetch_count       TINYINT UNSIGNED NOT NULL DEFAULT 0,
    input_tokens          BIGINT UNSIGNED NULL,
    output_tokens         BIGINT UNSIGNED NULL,
    total_tokens          BIGINT UNSIGNED NULL,
    elapsed_ms            BIGINT UNSIGNED NULL,
    cost_estimate_micro   BIGINT NULL,
    cost_currency         CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NULL,
    cost_known            TINYINT(1) NOT NULL DEFAULT 0,
    error_code            VARCHAR(64) NULL,
    error_message         VARCHAR(2000) NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    started_at            DATETIME(3) NULL,
    finished_at           DATETIME(3) NULL,
    PRIMARY KEY (id),
    KEY idx_ar_status_created (status, created_at),
    KEY idx_ar_contract_created (contract_version_id, created_at),
    KEY idx_ar_kb_version (knowledge_base_version_id),
    KEY idx_ar_rule_version (review_rule_version_id),
    KEY idx_ar_model (model_profile_id),
    CONSTRAINT chk_ar_type_guard CHECK (
        run_type <> 'REVIEW' OR (contract_version_id IS NOT NULL AND review_rule_version_id IS NOT NULL)
    ),
    CONSTRAINT chk_ar_approval_guard CHECK (run_type = 'REVIEW' OR status <> 'AWAITING_APPROVAL'),
    CONSTRAINT chk_ar_limits CHECK (
        model_rounds <= 8
        AND tool_calls <= 16
        AND structure_retries <= 1
        AND (mcp_search_count + web_search_count) <= 2
        AND (mcp_fetch_count + web_fetch_count) <= 3
    ),
    CONSTRAINT chk_ar_cost CHECK (
        cost_known = 0 OR (cost_estimate_micro IS NOT NULL AND cost_currency IS NOT NULL)
    ),
    CONSTRAINT fk_ar_contract_version FOREIGN KEY (contract_version_id)
        REFERENCES contract_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_ar_kb_version FOREIGN KEY (knowledge_base_version_id)
        REFERENCES knowledge_base_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_ar_rule_version FOREIGN KEY (review_rule_version_id)
        REFERENCES review_rule_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_ar_model_profile FOREIGN KEY (model_profile_id)
        REFERENCES model_profile(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='审查/问答任务运行记录：创建时固定合同版本、知识库版本、规则版本、模型和查询日期';

CREATE TABLE run_status_history (
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id                CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    from_status           ENUM('QUEUED','RUNNING','AWAITING_APPROVAL','COMPLETED','FAILED','PENDING') NULL,
    to_status             ENUM('QUEUED','RUNNING','AWAITING_APPROVAL','COMPLETED','FAILED','PENDING') NOT NULL,
    reason                VARCHAR(1000) NULL,
    changed_by            VARCHAR(128) NOT NULL DEFAULT 'system',
    changed_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_rsh_run_time (run_id, changed_at),
    CONSTRAINT fk_rsh_run FOREIGN KEY (run_id)
        REFERENCES agent_run(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='任务状态迁移历史，供重启恢复与审计';

CREATE TABLE review_task (
    run_id                CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    party_name            VARCHAR(255) NOT NULL,
    party_role            ENUM('SERVICE_PROVIDER','SERVICE_CLIENT','OTHER') NOT NULL,
    content_confirmation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    party_confirmation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (run_id),
    KEY idx_rt_content_confirmation (content_confirmation_id),
    KEY idx_rt_party_confirmation (party_confirmation_id),
    CONSTRAINT fk_rt_run FOREIGN KEY (run_id)
        REFERENCES agent_run(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_rt_content_confirmation FOREIGN KEY (content_confirmation_id)
        REFERENCES contract_version_confirmation(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_rt_party_confirmation FOREIGN KEY (party_confirmation_id)
        REFERENCES contract_version_confirmation(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='审查任务扩展：冻结我方主体与正文/主体确认记录';

CREATE TABLE question_task (
    run_id                CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    question_text         TEXT NOT NULL,
    scope_mode            ENUM('CURRENT_CONTRACT','HISTORY_CONTRACTS','CURRENT_AND_HISTORY') NOT NULL,
    related_run_id        CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (run_id),
    KEY idx_qt_related (related_run_id),
    CONSTRAINT fk_qt_run FOREIGN KEY (run_id)
        REFERENCES agent_run(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_qt_related FOREIGN KEY (related_run_id)
        REFERENCES question_task(run_id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='问答任务扩展：问题、范围模式及补充信息后的原问题关联';

CREATE TABLE question_task_contract (
    run_id                CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_version_id   CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    selection_kind        ENUM('CURRENT','HISTORY') NOT NULL,
    selection_order       TINYINT UNSIGNED NOT NULL,
    PRIMARY KEY (run_id, contract_version_id),
    UNIQUE KEY uk_qtc_run_order (run_id, selection_order),
    KEY idx_qtc_version (contract_version_id),
    CONSTRAINT chk_qtc_order CHECK (selection_order BETWEEN 1 AND 10),
    CONSTRAINT fk_qtc_run FOREIGN KEY (run_id)
        REFERENCES question_task(run_id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_qtc_version FOREIGN KEY (contract_version_id)
        REFERENCES contract_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='问答任务选定的合同版本范围；默认最多 10 份，不得检索未选合同';

-- ----------------------------------------------------------------------------
-- 9. 外部补查、外部调用、法律资料与预算流水
-- ----------------------------------------------------------------------------
CREATE TABLE supplement_attempt (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    run_id                CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    stage                 ENUM('LEGAL_MCP','OFFICIAL_WEB') NOT NULL,
    attempt_no            TINYINT UNSIGNED NOT NULL,
    status                ENUM('STARTED','SUCCEEDED','INSUFFICIENT','FAILED','SKIPPED') NOT NULL,
    search_count          TINYINT UNSIGNED NOT NULL DEFAULT 0,
    fetch_count           TINYINT UNSIGNED NOT NULL DEFAULT 0,
    result_summary        VARCHAR(2000) NULL,
    error_message         VARCHAR(1000) NULL,
    started_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    finished_at           DATETIME(3) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_sa_run_stage_attempt (run_id, stage, attempt_no),
    KEY idx_sa_run_time (run_id, started_at),
    CONSTRAINT chk_sa_attempt CHECK (attempt_no >= 1),
    CONSTRAINT chk_sa_counts CHECK (search_count <= 2 AND fetch_count <= 3),
    CONSTRAINT fk_sa_run FOREIGN KEY (run_id)
        REFERENCES agent_run(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='问答补查尝试：本地→法律 MCP→官方网页；失败/超限必须如实记录';

CREATE TABLE external_call (
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id                CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    supplement_attempt_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    step_no               INT UNSIGNED NOT NULL,
    call_kind             ENUM('MODEL','LEGAL_MCP','OFFICIAL_WEB') NOT NULL,
    provider              VARCHAR(64) NOT NULL,
    tool_name             VARCHAR(128) NULL,
    request_sha256        CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_summary       JSON NULL,
    send_state            ENUM('RESERVED','SENDING','UNCERTAIN','DONE','FAILED') NOT NULL DEFAULT 'RESERVED',
    provider_request_id   VARCHAR(255) NULL,
    provider_response_id  VARCHAR(255) NULL,
    response_payload      JSON NULL,
    response_sha256       CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    reused_from_call_id   BIGINT UNSIGNED NULL,
    http_status           SMALLINT UNSIGNED NULL,
    usage_json            JSON NULL,
    latency_ms            INT UNSIGNED NULL,
    cost_estimate_micro   BIGINT NULL,
    cost_currency         CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NULL,
    cost_known            TINYINT(1) NOT NULL DEFAULT 0,
    error_code            VARCHAR(64) NULL,
    error_message         VARCHAR(1000) NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    sent_at               DATETIME(3) NULL,
    completed_at          DATETIME(3) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_ec_run_step (run_id, step_no),
    KEY idx_ec_state_created (send_state, created_at),
    KEY idx_ec_provider (provider, tool_name),
    KEY idx_ec_reuse (reused_from_call_id),
    KEY idx_ec_supplement (supplement_attempt_id),
    CONSTRAINT chk_ec_step CHECK (step_no >= 1),
    CONSTRAINT chk_ec_done CHECK (send_state <> 'DONE' OR response_sha256 IS NOT NULL),
    CONSTRAINT chk_ec_cost CHECK (
        cost_known = 0 OR (cost_estimate_micro IS NOT NULL AND cost_currency IS NOT NULL)
    ),
    CONSTRAINT fk_ec_run FOREIGN KEY (run_id)
        REFERENCES agent_run(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_ec_supplement FOREIGN KEY (supplement_attempt_id)
        REFERENCES supplement_attempt(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_ec_reuse FOREIGN KEY (reused_from_call_id)
        REFERENCES external_call(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='模型/MCP/网页外部调用：任务+步骤唯一，发送状态不明转 UNCERTAIN，禁止自动重发';

CREATE TABLE legal_reference (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider              ENUM('PKULAW_MCP','OFFICIAL_WEB','LOCAL_KB','SIMULATED') NOT NULL,
    provider_ref          VARCHAR(255) NULL,
    title                 VARCHAR(500) NOT NULL,
    article_no            VARCHAR(64) NULL,
    issuer                VARCHAR(255) NULL,
    issue_date            DATE NULL,
    effective_date        DATE NULL,
    effect_status         ENUM('IN_FORCE','REPEALED','UNKNOWN') NOT NULL DEFAULT 'UNKNOWN',
    effect_status_source  VARCHAR(1000) NULL,
    source_url            VARCHAR(1000) NULL,
    content               LONGTEXT NULL,
    content_sha256        CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    retrieved_at          DATETIME(3) NOT NULL,
    verification_status   ENUM('UNVERIFIED','PENDING_REVIEW','VERIFIED','REJECTED') NOT NULL DEFAULT 'UNVERIFIED',
    external_call_id      BIGINT UNSIGNED NULL,
    supplement_attempt_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    promoted_snapshot_id  CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_lr_provider_ref (provider, provider_ref),
    KEY idx_lr_verification (verification_status, retrieved_at),
    KEY idx_lr_external_call (external_call_id),
    KEY idx_lr_supplement (supplement_attempt_id),
    KEY idx_lr_promoted_snapshot (promoted_snapshot_id),
    CONSTRAINT chk_lr_effect_source CHECK (
        effect_status = 'UNKNOWN' OR effect_status_source IS NOT NULL
    ),
    CONSTRAINT chk_lr_content_hash CHECK (content IS NULL OR content_sha256 IS NOT NULL),
    CONSTRAINT fk_lr_external_call FOREIGN KEY (external_call_id)
        REFERENCES external_call(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_lr_supplement FOREIGN KEY (supplement_attempt_id)
        REFERENCES supplement_attempt(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_lr_promoted_snapshot FOREIGN KEY (promoted_snapshot_id)
        REFERENCES knowledge_snapshot(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='MCP/官方网页法律资料：临时资料保持待核验，不得自动视为现行有效';

CREATE TABLE manual_call_review (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    call_id               BIGINT UNSIGNED NOT NULL,
    operator              VARCHAR(128) NOT NULL,
    vendor_basis          VARCHAR(2000) NOT NULL,
    original_request_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    conclusion            ENUM('CONFIRMED_DONE','CONFIRMED_NOT_SENT','INCONCLUSIVE') NOT NULL,
    budget_reserve_released TINYINT(1) NOT NULL DEFAULT 0,
    note                  VARCHAR(1000) NULL,
    reviewed_at           DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_mcr_call_time (call_id, reviewed_at),
    CONSTRAINT chk_mcr_released CHECK (budget_reserve_released IN (0,1)),
    CONSTRAINT fk_mcr_call FOREIGN KEY (call_id)
        REFERENCES external_call(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='发送结果不明的外部调用人工核对记录；不明确时保持待处理';

CREATE TABLE budget_ledger (
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id                CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    call_id               BIGINT UNSIGNED NULL,
    entry_type            ENUM('RESERVE','RELEASE','SPEND','ADJUST') NOT NULL,
    amount_micro          BIGINT NOT NULL,
    currency              CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'CNY',
    balance_after_micro   BIGINT NOT NULL,
    note                  VARCHAR(500) NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_bl_run_time (run_id, created_at),
    KEY idx_bl_call (call_id),
    CONSTRAINT chk_bl_sign CHECK (
        (entry_type = 'RESERVE' AND amount_micro >= 0)
        OR (entry_type = 'RELEASE' AND amount_micro <= 0)
        OR entry_type IN ('SPEND','ADJUST')
    ),
    CONSTRAINT fk_bl_run FOREIGN KEY (run_id)
        REFERENCES agent_run(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_bl_call FOREIGN KEY (call_id)
        REFERENCES external_call(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='预算预留/释放/结算流水；未知费用不得记为 0';

-- ----------------------------------------------------------------------------
-- 10. 运行事件、引用与审查结果
-- ----------------------------------------------------------------------------
CREATE TABLE run_event (
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id                CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    seq_no                INT UNSIGNED NOT NULL,
    event_type            ENUM('RUN_STATUS','MODEL_CALL','TOOL_CALL','VALIDATION','SUPPLEMENT',
                               'HUMAN_DECISION','EXPORT','RECOVERY','SYSTEM') NOT NULL,
    tool_name             VARCHAR(128) NULL,
    status                ENUM('OK','ERROR','INFO','WARNING') NOT NULL DEFAULT 'INFO',
    message               VARCHAR(1000) NULL,
    details_json          JSON NULL,
    elapsed_ms            INT UNSIGNED NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_re_run_seq (run_id, seq_no),
    KEY idx_re_run_time (run_id, created_at),
    KEY idx_re_type (event_type, created_at),
    CONSTRAINT chk_re_seq CHECK (seq_no >= 1),
    CONSTRAINT fk_re_run FOREIGN KEY (run_id)
        REFERENCES agent_run(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='任务运行事件：工具事件、校验、补查、人工决定等；不保存模型内部推理';

CREATE TABLE citation (
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    source_type           ENUM('CONTRACT_BLOCK','KNOWLEDGE_CHUNK','LEGAL_REFERENCE','OFFICIAL_WEB') NOT NULL,
    source_ref            VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    source_version_id     CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    source_version_label  VARCHAR(128) NULL,
    quote_text            TEXT NOT NULL,
    quote_sha256          CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    locator_json          JSON NOT NULL,
    validation_status     ENUM('PENDING','PASSED','FAILED') NOT NULL DEFAULT 'PENDING',
    validation_note       VARCHAR(500) NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_cit_source (source_type, source_version_id, source_ref),
    KEY idx_cit_validation (validation_status, created_at),
    CONSTRAINT chk_cit_quote CHECK (CHAR_LENGTH(quote_text) >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='统一引用：来源类型、来源 ID、版本、位置、原文片段和校验结果';

CREATE TABLE review_result (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    run_id                CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_version_id   CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    review_rule_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    validation_status     ENUM('PENDING','PASSED','FAILED') NOT NULL DEFAULT 'PENDING',
    validation_details    JSON NULL,
    full_text_covered     TINYINT(1) NOT NULL DEFAULT 0,
    coverage_block_count  INT UNSIGNED NOT NULL DEFAULT 0,
    total_block_count     INT UNSIGNED NOT NULL DEFAULT 0,
    report_json           JSON NOT NULL,
    validated_at          DATETIME(3) NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_rres_run (run_id),
    KEY idx_rres_contract (contract_version_id, created_at),
    KEY idx_rres_rule (review_rule_version_id),
    CONSTRAINT chk_rres_coverage CHECK (
        full_text_covered IN (0,1) AND coverage_block_count <= total_block_count
    ),
    CONSTRAINT chk_rres_passed CHECK (validation_status <> 'PASSED' OR validated_at IS NOT NULL),
    CONSTRAINT fk_rres_run FOREIGN KEY (run_id)
        REFERENCES agent_run(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_rres_contract FOREIGN KEY (contract_version_id)
        REFERENCES contract_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_rres_rule FOREIGN KEY (review_rule_version_id)
        REFERENCES review_rule_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='审查结果头：五项结果、校验状态与全文覆盖情况';

CREATE TABLE review_finding (
    id                    BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    review_result_id      CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_id               ENUM('PAYMENT','DELIVERY','ACCEPTANCE','IP','LIABILITY') NOT NULL,
    status                ENUM('RISK','MISSING','NO_ISSUE','UNCERTAIN') NOT NULL,
    explanation           VARCHAR(1500) NOT NULL,
    seq_no                TINYINT UNSIGNED NOT NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_rf_result_rule (review_result_id, rule_id),
    UNIQUE KEY uk_rf_result_seq (review_result_id, seq_no),
    KEY idx_rf_result (review_result_id),
    CONSTRAINT chk_rf_seq CHECK (seq_no BETWEEN 1 AND 5),
    CONSTRAINT fk_rf_result FOREIGN KEY (review_result_id)
        REFERENCES review_result(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='五项审查结果：每项恰好一次，状态仅 RISK/MISSING/NO_ISSUE/UNCERTAIN';

CREATE TABLE review_finding_citation (
    finding_id            BIGINT UNSIGNED NOT NULL,
    citation_id           BIGINT UNSIGNED NOT NULL,
    citation_role         ENUM('EVIDENCE','REFERENCE') NOT NULL,
    seq_no                TINYINT UNSIGNED NOT NULL DEFAULT 1,
    PRIMARY KEY (finding_id, citation_id, citation_role),
    UNIQUE KEY uk_rfc_finding_role_seq (finding_id, citation_role, seq_no),
    KEY idx_rfc_citation (citation_id),
    CONSTRAINT chk_rfc_seq CHECK (seq_no >= 1),
    CONSTRAINT fk_rfc_finding FOREIGN KEY (finding_id)
        REFERENCES review_finding(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_rfc_citation FOREIGN KEY (citation_id)
        REFERENCES citation(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='审查发现与引用：EVIDENCE 为合同证据，REFERENCE 为参考资料依据';

CREATE TABLE review_revision (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    candidate_id          VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    review_result_id      CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    rule_id               ENUM('PAYMENT','DELIVERY','ACCEPTANCE','IP','LIABILITY') NOT NULL,
    operation             ENUM('REPLACE','INSERT_BEFORE','INSERT_AFTER') NOT NULL,
    target_contract_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    anchor_block_id       VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    original_text         MEDIUMTEXT NOT NULL,
    replacement_text      TEXT NOT NULL,
    reason                VARCHAR(1000) NOT NULL,
    source_text_sha256    CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status                ENUM('PROPOSED','INVALIDATED') NOT NULL DEFAULT 'PROPOSED',
    invalidated_at        DATETIME(3) NULL,
    invalidated_reason    VARCHAR(500) NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_rrev_result_candidate (review_result_id, candidate_id),
    KEY idx_rrev_result (review_result_id),
    KEY idx_rrev_anchor (target_contract_version_id, anchor_block_id),
    CONSTRAINT chk_rrev_candidate CHECK (CHAR_LENGTH(candidate_id) >= 1),
    CONSTRAINT chk_rrev_invalidated CHECK (
        status <> 'INVALIDATED' OR (invalidated_at IS NOT NULL AND invalidated_reason IS NOT NULL)
    ),
    CONSTRAINT fk_rrev_result FOREIGN KEY (review_result_id)
        REFERENCES review_result(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_rrev_anchor FOREIGN KEY (target_contract_version_id, anchor_block_id)
        REFERENCES contract_block(contract_version_id, block_id)
        ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='修改候选：绑定目标版本、锚点块、原文、建议和原文摘要；原文变化即失效';

CREATE TABLE question_result (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    run_id                CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    business_status       ENUM('ANSWERED','INSUFFICIENT','NEEDS_INFO','FAILED') NOT NULL,
    answer_text           LONGTEXT NULL,
    insufficient_reason   VARCHAR(2000) NULL,
    needed_info           VARCHAR(1000) NULL,
    failure_reason        VARCHAR(2000) NULL,
    retrieval_scope_json  JSON NOT NULL,
    supplement_status     ENUM('NOT_ATTEMPTED','LOCAL_ONLY','MCP_SUCCEEDED','MCP_INSUFFICIENT',
                               'WEB_SUCCEEDED','WEB_INSUFFICIENT','FAILED','DISABLED') NOT NULL
                          DEFAULT 'NOT_ATTEMPTED',
    supplement_note       VARCHAR(2000) NULL,
    validation_status     ENUM('PENDING','PASSED','FAILED') NOT NULL DEFAULT 'PENDING',
    validation_details    JSON NULL,
    validated_at          DATETIME(3) NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_qres_run (run_id),
    KEY idx_qres_business (business_status, created_at),
    CONSTRAINT chk_qres_answered CHECK (business_status <> 'ANSWERED' OR answer_text IS NOT NULL),
    CONSTRAINT chk_qres_insufficient CHECK (
        business_status <> 'INSUFFICIENT' OR insufficient_reason IS NOT NULL
    ),
    CONSTRAINT chk_qres_needs_info CHECK (
        business_status <> 'NEEDS_INFO' OR needed_info IS NOT NULL
    ),
    CONSTRAINT chk_qres_failed CHECK (
        business_status <> 'FAILED' OR failure_reason IS NOT NULL
    ),
    CONSTRAINT fk_qres_run FOREIGN KEY (run_id)
        REFERENCES agent_run(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='问答业务结果：ANSWERED 与任务完成分开统计；INSUFFICIENT/NEEDS_INFO 不得伪装成功';

CREATE TABLE question_citation (
    question_result_id    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    citation_id           BIGINT UNSIGNED NOT NULL,
    seq_no                TINYINT UNSIGNED NOT NULL,
    usage_type            ENUM('ANSWER_BASIS','BACKGROUND') NOT NULL DEFAULT 'ANSWER_BASIS',
    PRIMARY KEY (question_result_id, citation_id),
    UNIQUE KEY uk_qc_result_seq (question_result_id, seq_no),
    KEY idx_qc_citation (citation_id),
    CONSTRAINT chk_qc_seq CHECK (seq_no >= 1),
    CONSTRAINT fk_qc_result FOREIGN KEY (question_result_id)
        REFERENCES question_result(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_qc_citation FOREIGN KEY (citation_id)
        REFERENCES citation(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='问答引用：可定位来源、版本和原文片段；ANSWERED 至少一条通过校验的引用';

CREATE TABLE run_block_coverage (
    run_id                CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    contract_version_id   CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    block_id              VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    first_read_seq        INT UNSIGNED NOT NULL,
    last_read_seq         INT UNSIGNED NOT NULL,
    read_count            INT UNSIGNED NOT NULL DEFAULT 1,
    PRIMARY KEY (run_id, block_id),
    KEY idx_rbc_version_block (contract_version_id, block_id),
    CONSTRAINT chk_rbc_seq CHECK (first_read_seq >= 1 AND last_read_seq >= first_read_seq),
    CONSTRAINT chk_rbc_count CHECK (read_count >= 1),
    CONSTRAINT fk_rbc_run FOREIGN KEY (run_id)
        REFERENCES agent_run(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_rbc_block FOREIGN KEY (contract_version_id, block_id)
        REFERENCES contract_block(contract_version_id, block_id)
        ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='任务读取合同块的覆盖范围；MISSING/NO_ISSUE 前必须完成全文覆盖';

-- ----------------------------------------------------------------------------
-- 11. 人工确认、决定明细与接口幂等
-- ----------------------------------------------------------------------------
CREATE TABLE review_decision (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    run_id                CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_sha256        CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    accepted_count        INT UNSIGNED NOT NULL DEFAULT 0,
    rejected_count        INT UNSIGNED NOT NULL DEFAULT 0,
    result_contract_version_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    no_content_change     TINYINT(1) NOT NULL DEFAULT 0,
    decided_by            VARCHAR(128) NOT NULL,
    decided_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_rd_run (run_id),
    KEY idx_rd_result_version (result_contract_version_id),
    CONSTRAINT chk_rd_no_change CHECK (
        (accepted_count = 0 AND no_content_change = 1 AND result_contract_version_id IS NULL)
        OR (accepted_count > 0 AND no_content_change = 0 AND result_contract_version_id IS NOT NULL)
    ),
    CONSTRAINT fk_rd_run FOREIGN KEY (run_id)
        REFERENCES agent_run(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_rd_result_version FOREIGN KEY (result_contract_version_id)
        REFERENCES contract_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='修改决定：与确认后版本同事务保存；重复提交返回既有结果，不重复生成版本';

CREATE TABLE revision_decision_item (
    decision_id           CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    revision_id           CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    decision              ENUM('ACCEPTED','REJECTED') NOT NULL,
    note                  VARCHAR(500) NULL,
    PRIMARY KEY (decision_id, revision_id),
    KEY idx_rdi_revision (revision_id),
    CONSTRAINT fk_rdi_decision FOREIGN KEY (decision_id)
        REFERENCES review_decision(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_rdi_revision FOREIGN KEY (revision_id)
        REFERENCES review_revision(id) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='逐条接受/拒绝明细；未确认修改不得生效';

CREATE TABLE idempotency_record (
    id                    CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scope                 ENUM('CREATE_REVIEW','CREATE_QUESTION','SUBMIT_REVIEW_DECISION',
                               'IMPORT_KNOWLEDGE_SNAPSHOT','PUBLISH_KNOWLEDGE_VERSION',
                               'EXPORT_CONTRACT','MANUAL_CALL_REVIEW') NOT NULL,
    idempotency_key       VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    request_sha256        CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state                 ENUM('IN_PROGRESS','COMPLETED','FAILED') NOT NULL DEFAULT 'IN_PROGRESS',
    resource_type         VARCHAR(64) NOT NULL,
    resource_id           VARCHAR(64) NULL,
    response_json         JSON NULL,
    created_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at            DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_ir_scope_key (scope, idempotency_key),
    KEY idx_ir_resource (resource_type, resource_id),
    CONSTRAINT chk_ir_completed CHECK (state <> 'COMPLETED' OR resource_id IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='API 幂等记录：同 scope+key 同内容复用结果，不同内容拒绝覆盖';

-- ----------------------------------------------------------------------------
-- 12. 延迟外键（解决循环引用）
-- ----------------------------------------------------------------------------
ALTER TABLE contract
    ADD CONSTRAINT fk_contract_current_version FOREIGN KEY (current_version_id)
        REFERENCES contract_version(id) ON DELETE RESTRICT ON UPDATE RESTRICT;

ALTER TABLE contract_version
    ADD CONSTRAINT fk_cv_created_run FOREIGN KEY (created_by_run_id)
        REFERENCES agent_run(id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    ADD CONSTRAINT fk_cv_created_decision FOREIGN KEY (created_by_decision_id)
        REFERENCES review_decision(id) ON DELETE RESTRICT ON UPDATE RESTRICT;

-- ----------------------------------------------------------------------------
-- 13. 数据库级不可变约束
-- ----------------------------------------------------------------------------
DELIMITER $$

DROP TRIGGER IF EXISTS trg_cvc_immutable$$
CREATE TRIGGER trg_cvc_immutable
BEFORE UPDATE ON contract_version_confirmation
FOR EACH ROW
BEGIN
    SIGNAL SQLSTATE '45000'
        SET MESSAGE_TEXT = '合同确认记录不可修改；请对新的合同版本重新确认';
END$$

DROP TRIGGER IF EXISTS trg_ksn_published_immutable$$
CREATE TRIGGER trg_ksn_published_immutable
BEFORE UPDATE ON knowledge_snapshot
FOR EACH ROW
BEGIN
    IF OLD.publish_status = 'PUBLISHED' AND (
        NEW.publish_status <> 'PUBLISHED'
        OR NOT (NEW.source_id <=> OLD.source_id)
        OR NOT (NEW.revision_no <=> OLD.revision_no)
        OR NOT (NEW.version_label <=> OLD.version_label)
        OR NOT (NEW.title <=> OLD.title)
        OR NOT (NEW.content <=> OLD.content)
        OR NOT (NEW.content_sha256 <=> OLD.content_sha256)
        OR NOT (NEW.source_url <=> OLD.source_url)
        OR NOT (NEW.legal_effect_status <=> OLD.legal_effect_status)
        OR NOT (NEW.legal_effect_source <=> OLD.legal_effect_source)
        OR NOT (NEW.issuing_authority <=> OLD.issuing_authority)
        OR NOT (NEW.issue_date <=> OLD.issue_date)
        OR NOT (NEW.effective_date <=> OLD.effective_date)
        OR NOT (NEW.verified_at <=> OLD.verified_at)
        OR NOT (NEW.verified_by <=> OLD.verified_by)
        OR NOT (NEW.published_at <=> OLD.published_at)
        OR NOT (NEW.published_kb_version_id <=> OLD.published_kb_version_id)
    ) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = '已发布快照不可原地修改；请创建新的资料快照';
    END IF;
END$$

DROP TRIGGER IF EXISTS trg_ksn_published_no_delete$$
CREATE TRIGGER trg_ksn_published_no_delete
BEFORE DELETE ON knowledge_snapshot
FOR EACH ROW
BEGIN
    IF OLD.publish_status = 'PUBLISHED' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = '已发布快照不可删除';
    END IF;
END$$

DROP TRIGGER IF EXISTS trg_kbvi_require_published$$
CREATE TRIGGER trg_kbvi_require_published
BEFORE INSERT ON knowledge_base_version_item
FOR EACH ROW
BEGIN
    DECLARE v_publish_status VARCHAR(32);
    DECLARE v_content_sha VARCHAR(64);

    SELECT publish_status, content_sha256 INTO v_publish_status, v_content_sha
      FROM knowledge_snapshot
     WHERE id = NEW.snapshot_id;

    IF v_publish_status IS NULL OR v_publish_status <> 'PUBLISHED' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = '知识库版本只能包含已发布快照';
    END IF;

    IF NOT (NEW.snapshot_content_sha256 <=> v_content_sha) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = '知识库版本成员快照摘要与资料快照不一致';
    END IF;
END$$

DROP TRIGGER IF EXISTS trg_rt_confirmations$$
CREATE TRIGGER trg_rt_confirmations
BEFORE INSERT ON review_task
FOR EACH ROW
BEGIN
    DECLARE v_run_type VARCHAR(16);
    DECLARE v_run_cv CHAR(36);
    DECLARE v_content_cv CHAR(36);
    DECLARE v_content_type VARCHAR(16);
    DECLARE v_party_cv CHAR(36);
    DECLARE v_party_type VARCHAR(16);
    DECLARE v_party_name VARCHAR(255);
    DECLARE v_party_role VARCHAR(32);

    SELECT run_type, contract_version_id INTO v_run_type, v_run_cv
      FROM agent_run WHERE id = NEW.run_id;

    SELECT contract_version_id, confirmation_type INTO v_content_cv, v_content_type
      FROM contract_version_confirmation WHERE id = NEW.content_confirmation_id;

    SELECT contract_version_id, confirmation_type, party_name, party_role
      INTO v_party_cv, v_party_type, v_party_name, v_party_role
      FROM contract_version_confirmation WHERE id = NEW.party_confirmation_id;

    IF v_run_type <> 'REVIEW'
       OR v_content_type <> 'CONTENT'
       OR v_party_type <> 'PARTY'
       OR NOT (v_run_cv <=> v_content_cv)
       OR NOT (v_run_cv <=> v_party_cv)
       OR NOT (NEW.party_name <=> v_party_name)
       OR NOT (NEW.party_role <=> v_party_role) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = '审查任务的主体/正文确认与合同版本不匹配';
    END IF;
END$$

DROP TRIGGER IF EXISTS trg_qt_question_run$$
CREATE TRIGGER trg_qt_question_run
BEFORE INSERT ON question_task
FOR EACH ROW
BEGIN
    DECLARE v_run_type VARCHAR(16);

    SELECT run_type INTO v_run_type FROM agent_run WHERE id = NEW.run_id;

    IF v_run_type <> 'QUESTION' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = '问答任务必须关联 QUESTION 类型运行记录';
    END IF;
END$$

DROP TRIGGER IF EXISTS trg_rres_match_run$$
CREATE TRIGGER trg_rres_match_run
BEFORE INSERT ON review_result
FOR EACH ROW
BEGIN
    DECLARE v_run_type VARCHAR(16);
    DECLARE v_run_cv CHAR(36);
    DECLARE v_run_rule CHAR(36);

    SELECT run_type, contract_version_id, review_rule_version_id
      INTO v_run_type, v_run_cv, v_run_rule
      FROM agent_run WHERE id = NEW.run_id;

    IF v_run_type <> 'REVIEW'
       OR NOT (v_run_cv <=> NEW.contract_version_id)
       OR NOT (v_run_rule <=> NEW.review_rule_version_id) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = '审查结果的合同版本或规则版本与任务不一致';
    END IF;
END$$

DROP TRIGGER IF EXISTS trg_rrev_match_result$$
CREATE TRIGGER trg_rrev_match_result
BEFORE INSERT ON review_revision
FOR EACH ROW
BEGIN
    DECLARE v_result_cv CHAR(36);
    DECLARE v_version_sha CHAR(64);
    DECLARE v_block_text MEDIUMTEXT;

    SELECT contract_version_id INTO v_result_cv
      FROM review_result WHERE id = NEW.review_result_id;

    SELECT text_sha256 INTO v_version_sha
      FROM contract_version WHERE id = NEW.target_contract_version_id;

    SELECT text INTO v_block_text
      FROM contract_block
     WHERE contract_version_id = NEW.target_contract_version_id
       AND block_id = NEW.anchor_block_id;

    IF NOT (v_result_cv <=> NEW.target_contract_version_id)
       OR NOT (v_version_sha <=> NEW.source_text_sha256)
       OR NOT (v_block_text <=> NEW.original_text) THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = '修改候选未绑定当前合同版本原文或摘要已变化';
    END IF;
END$$

DROP TRIGGER IF EXISTS trg_rd_match_run$$
CREATE TRIGGER trg_rd_match_run
BEFORE INSERT ON review_decision
FOR EACH ROW
BEGIN
    DECLARE v_run_type VARCHAR(16);
    DECLARE v_run_cv CHAR(36);
    DECLARE v_result_parent CHAR(36);

    SELECT run_type, contract_version_id INTO v_run_type, v_run_cv
      FROM agent_run WHERE id = NEW.run_id;

    IF v_run_type <> 'REVIEW' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = '修改决定只能关联审查任务';
    END IF;

    IF NEW.result_contract_version_id IS NOT NULL THEN
        SELECT parent_version_id INTO v_result_parent
          FROM contract_version WHERE id = NEW.result_contract_version_id;

        IF NOT (v_result_parent <=> v_run_cv) THEN
            SIGNAL SQLSTATE '45000'
                SET MESSAGE_TEXT = '确认后的新版本必须直接派生自任务合同版本';
        END IF;
    END IF;
END$$

DROP TRIGGER IF EXISTS trg_qres_question_run$$
CREATE TRIGGER trg_qres_question_run
BEFORE INSERT ON question_result
FOR EACH ROW
BEGIN
    DECLARE v_run_type VARCHAR(16);

    SELECT run_type INTO v_run_type FROM agent_run WHERE id = NEW.run_id;

    IF v_run_type <> 'QUESTION' THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = '问答结果只能关联 QUESTION 类型运行记录';
    END IF;
END$$

DELIMITER ;
