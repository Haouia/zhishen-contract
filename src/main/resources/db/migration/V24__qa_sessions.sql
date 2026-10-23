CREATE TABLE qa_sessions (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    scope_kind VARCHAR(16) NOT NULL,
    scope_project_id BIGINT NULL,
    scope_contract_type VARCHAR(24) NULL,
    scope_contract_id BIGINT NULL,
    version_mode VARCHAR(16) NOT NULL DEFAULT 'LATEST',
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    FOREIGN KEY(user_id) REFERENCES users(id),
    INDEX qa_sessions_user(user_id,updated_at),
    CONSTRAINT qa_scope_kind CHECK(scope_kind IN ('PROJECT','CONTRACT_TYPE','CONTRACT','ALL_VISIBLE')),
    CONSTRAINT qa_version_mode CHECK(version_mode IN ('LATEST','PINNED'))
) ENGINE=InnoDB;

CREATE TABLE qa_session_versions (
    session_id BIGINT NOT NULL,
    contract_id BIGINT NOT NULL,
    version_id BIGINT NOT NULL,
    chosen_at DATETIME NOT NULL,
    PRIMARY KEY(session_id,contract_id),
    FOREIGN KEY(session_id) REFERENCES qa_sessions(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE qa_messages (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    role VARCHAR(16) NOT NULL,
    content TEXT NOT NULL,
    scope_snapshot TEXT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ANSWERED',
    created_at DATETIME NOT NULL,
    FOREIGN KEY(session_id) REFERENCES qa_sessions(id) ON DELETE CASCADE,
    INDEX qa_messages_session(session_id,id),
    CONSTRAINT qa_message_role CHECK(role IN ('user','assistant')),
    CONSTRAINT qa_message_status CHECK(status IN ('ANSWERED','NO_EVIDENCE','DEGRADED'))
) ENGINE=InnoDB;

CREATE TABLE qa_answers (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    message_id BIGINT NOT NULL UNIQUE,
    session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    question TEXT NOT NULL,
    sections JSON NOT NULL,
    coverage JSON NOT NULL,
    mode VARCHAR(24) NOT NULL DEFAULT 'OFFLINE_STRUCTURED',
    source_snapshot TEXT NOT NULL,
    created_at DATETIME NOT NULL,
    FOREIGN KEY(message_id) REFERENCES qa_messages(id) ON DELETE CASCADE,
    INDEX qa_answers_session(session_id,id)
) ENGINE=InnoDB;

CREATE TABLE qa_answer_sources (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    answer_id BIGINT NOT NULL,
    contract_id BIGINT NOT NULL,
    version_id BIGINT NULL,
    contract_title_snapshot VARCHAR(120) NOT NULL DEFAULT '',
    version_number INT NULL,
    version_hash CHAR(64) NULL,
    analysis_state VARCHAR(20) NOT NULL,
    covered TINYINT NOT NULL DEFAULT 1,
    FOREIGN KEY(answer_id) REFERENCES qa_answers(id) ON DELETE CASCADE,
    INDEX qa_answer_sources_answer(answer_id),
    CONSTRAINT qa_source_state CHECK(analysis_state IN ('ANALYZED','ANALYZED_LEGACY','UNANALYZED','UNKNOWN','UNAVAILABLE'))
) ENGINE=InnoDB;

CREATE TABLE qa_answer_refs (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    answer_id BIGINT NOT NULL,
    section VARCHAR(16) NOT NULL,
    contract_id BIGINT NOT NULL,
    version_id BIGINT NOT NULL,
    paragraph_no INT NULL,
    quote TEXT NULL,
    fact_code VARCHAR(40) NULL,
    rule_code VARCHAR(40) NULL,
    legal_source_id BIGINT NULL,
    legal_article VARCHAR(128) NULL,
    FOREIGN KEY(answer_id) REFERENCES qa_answers(id) ON DELETE CASCADE,
    INDEX qa_answer_refs_answer(answer_id),
    CONSTRAINT qa_ref_section CHECK(section IN ('facts','risks','legal_basis','pending'))
) ENGINE=InnoDB;
