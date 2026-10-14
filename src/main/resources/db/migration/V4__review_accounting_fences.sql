-- Additive migration: never change the checksum of an existing migration.
ALTER TABLE review_requests ADD COLUMN configuration_hash CHAR(64) NULL;
ALTER TABLE review_attempts
    ADD COLUMN usage_date DATE NULL,
    ADD COLUMN budget_settled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN resolution VARCHAR(16) NULL,
    ADD COLUMN resolution_reason VARCHAR(500) NULL,
    ADD COLUMN resolved_by BIGINT NULL,
    ADD COLUMN resolved_at DATETIME NULL;
UPDATE review_attempts SET usage_date=DATE(claimed_at),
    budget_settled=(status NOT IN ('CLAIMED','SENT'));
ALTER TABLE review_attempts MODIFY COLUMN usage_date DATE NOT NULL;
