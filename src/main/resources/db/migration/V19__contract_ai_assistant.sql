ALTER TABLE review_requests
    ADD COLUMN task_kind VARCHAR(24) NOT NULL DEFAULT 'REVIEW',
    ADD COLUMN validation_budget TEXT NULL,
    ADD UNIQUE KEY review_version_kind(version_id,task_kind),
    ADD CONSTRAINT review_task_kind CHECK(task_kind IN ('REVIEW','AI_ANALYSIS'));
ALTER TABLE review_requests DROP INDEX version_id;
ALTER TABLE review_attempts ADD COLUMN task_kind VARCHAR(24) NOT NULL DEFAULT 'REVIEW';

CREATE TABLE contract_ai_analyses (
    request_id BIGINT PRIMARY KEY, input_hash CHAR(64) NOT NULL,
    review_side VARCHAR(16) NOT NULL DEFAULT 'PARTY_B', output LONGTEXT NOT NULL,
    created_at DATETIME NOT NULL,
    FOREIGN KEY(request_id) REFERENCES review_requests(id) ON DELETE CASCADE,
    CONSTRAINT analysis_side CHECK(review_side='PARTY_B')
) ENGINE=InnoDB;
CREATE TABLE ai_revision_candidates (
    id CHAR(36) COLLATE ascii_bin PRIMARY KEY, analysis_id BIGINT NOT NULL,
    rule_code VARCHAR(32) NOT NULL, paragraph_no INT NOT NULL,
    original_text TEXT NOT NULL, replacement_text TEXT NOT NULL, reason TEXT NOT NULL,
    review_status VARCHAR(16) NOT NULL DEFAULT 'pending',
    FOREIGN KEY(analysis_id) REFERENCES contract_ai_analyses(request_id) ON DELETE CASCADE,
    UNIQUE KEY analysis_paragraph(analysis_id,paragraph_no),
    CONSTRAINT candidate_review_status CHECK(review_status IN ('pending','accepted','rejected'))
) ENGINE=InnoDB;
CREATE TABLE ai_revision_reviews (
    id BIGINT PRIMARY KEY AUTO_INCREMENT, candidate_id CHAR(36) COLLATE ascii_bin NOT NULL,
    actor_id BIGINT NOT NULL, actor_recovery_id CHAR(36) NOT NULL,
    decision VARCHAR(16) NOT NULL, reason VARCHAR(1000) NOT NULL, created_at DATETIME NOT NULL,
    FOREIGN KEY(candidate_id) REFERENCES ai_revision_candidates(id) ON DELETE CASCADE
) ENGINE=InnoDB;
CREATE TABLE ai_revision_adoptions (
    analysis_id BIGINT PRIMARY KEY, selection_sha256 CHAR(64) NOT NULL,
    candidate_ids TEXT NOT NULL, version_id BIGINT NOT NULL, actor_id BIGINT NOT NULL, created_at DATETIME NOT NULL,
    FOREIGN KEY(analysis_id) REFERENCES contract_ai_analyses(request_id) ON DELETE CASCADE,
    FOREIGN KEY(version_id) REFERENCES versions(id) ON DELETE CASCADE
) ENGINE=InnoDB;
