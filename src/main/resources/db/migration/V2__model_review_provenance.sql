-- Additive migration: old reports remain mock; no source contract text is copied here.
ALTER TABLE reports
    MODIFY COLUMN sample_id VARCHAR(8) NULL,
    ADD COLUMN provider VARCHAR(32) NOT NULL DEFAULT 'mock',
    ADD COLUMN model_name VARCHAR(100) NOT NULL DEFAULT 'fixture-v1',
    ADD COLUMN prompt_version VARCHAR(50) NOT NULL DEFAULT 'mock-v1',
    ADD COLUMN policy_version VARCHAR(50) NOT NULL DEFAULT 'v4.0',
    ADD COLUMN input_hash CHAR(64) NULL,
    ADD COLUMN validation_status VARCHAR(30) NOT NULL DEFAULT 'VALIDATED';

CREATE TABLE review_requests (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    contract_id BIGINT NOT NULL,
    version_id BIGINT NOT NULL UNIQUE,
    user_id BIGINT NOT NULL,
    input_hash CHAR(64) NOT NULL,
    provider VARCHAR(32) NOT NULL,
    model_name VARCHAR(100) NOT NULL,
    prompt_version VARCHAR(50) NOT NULL,
    policy_version VARCHAR(50) NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempt_count INT NOT NULL DEFAULT 1,
    external_consent_at DATETIME NULL,
    prompt_tokens BIGINT NULL,
    completion_tokens BIGINT NULL,
    total_tokens BIGINT NULL,
    latency_ms BIGINT NULL,
    error_code VARCHAR(100) NULL,
    report_id BIGINT NULL,
    started_at DATETIME NOT NULL,
    finished_at DATETIME NULL,
    updated_at DATETIME NOT NULL,
    FOREIGN KEY(contract_id) REFERENCES contracts(id) ON DELETE CASCADE,
    FOREIGN KEY(version_id) REFERENCES versions(id) ON DELETE CASCADE,
    FOREIGN KEY(user_id) REFERENCES users(id),
    FOREIGN KEY(report_id) REFERENCES reports(id) ON DELETE SET NULL,
    INDEX review_status(status, started_at),
    INDEX review_user(user_id, started_at),
    CONSTRAINT review_request_status CHECK(status IN ('RUNNING','SUCCEEDED','FAILED','UNCERTAIN'))
) ENGINE=InnoDB;

-- Keep attempts independent of contract/report deletion. This is a call-count cap, not a currency budget.
CREATE TABLE model_daily_usage (
    user_id BIGINT NOT NULL,
    usage_date DATE NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    PRIMARY KEY(user_id,usage_date),
    FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;
