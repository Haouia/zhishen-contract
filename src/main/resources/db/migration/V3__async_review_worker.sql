-- Phase 3: durable asynchronous dispatch, per-call ledger and conservative token budgeting.
ALTER TABLE review_requests
    DROP CHECK review_request_status,
    MODIFY COLUMN status VARCHAR(16) NOT NULL,
    ADD COLUMN queued_at DATETIME NULL AFTER external_consent_at,
    ADD COLUMN lease_owner VARCHAR(100) NULL AFTER queued_at,
    ADD COLUMN lease_expires_at DATETIME NULL AFTER lease_owner,
    ADD COLUMN last_heartbeat_at DATETIME NULL AFTER lease_expires_at,
    ADD COLUMN next_attempt_at DATETIME NULL AFTER last_heartbeat_at,
    ADD CONSTRAINT review_request_status CHECK(status IN ('QUEUED','RUNNING','SUCCEEDED','FAILED','UNCERTAIN')),
    ADD INDEX review_queue(status,next_attempt_at,id),
    ADD INDEX review_lease(status,lease_expires_at);

ALTER TABLE model_daily_usage
    ADD COLUMN reserved_tokens BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN consumed_tokens BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN uncertain_tokens BIGINT NOT NULL DEFAULT 0;

-- No foreign key by design: the billing/audit ledger survives contract or request deletion.
CREATE TABLE review_attempts (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    request_id BIGINT NOT NULL,
    contract_id_snapshot BIGINT NOT NULL,
    version_id_snapshot BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    attempt_no INT NOT NULL,
    invocation_id CHAR(36) COLLATE ascii_bin NOT NULL UNIQUE,
    provider VARCHAR(32) NOT NULL,
    model_name VARCHAR(100) NOT NULL,
    worker_id VARCHAR(100) NOT NULL,
    status VARCHAR(16) NOT NULL,
    reserved_tokens BIGINT NOT NULL DEFAULT 0,
    prompt_tokens BIGINT NULL,
    completion_tokens BIGINT NULL,
    total_tokens BIGINT NULL,
    latency_ms BIGINT NULL,
    error_code VARCHAR(100) NULL,
    claimed_at DATETIME NOT NULL,
    sent_at DATETIME NULL,
    finished_at DATETIME NULL,
    lease_expires_at DATETIME NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    UNIQUE(request_id,attempt_no),
    INDEX attempt_request(request_id,id),
    INDEX attempt_status(status,lease_expires_at),
    INDEX attempt_user(user_id,created_at),
    CONSTRAINT review_attempt_status CHECK(status IN ('CLAIMED','SENT','SUCCEEDED','FAILED','UNCERTAIN','ABANDONED'))
) ENGINE=InnoDB;

CREATE TABLE model_runtime_state (
    id TINYINT PRIMARY KEY,
    updated_at DATETIME NOT NULL
) ENGINE=InnoDB;
INSERT INTO model_runtime_state(id,updated_at) VALUES(1,UTC_TIMESTAMP());
