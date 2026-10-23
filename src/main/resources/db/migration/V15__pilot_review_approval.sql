-- Preserve the approval reference for each request, attempt and validated report.
ALTER TABLE review_requests ADD COLUMN approval_reference VARCHAR(80) NULL, ADD COLUMN approval_sha256 CHAR(64) NULL;
ALTER TABLE review_attempts ADD COLUMN approval_reference VARCHAR(80) NULL, ADD COLUMN approval_sha256 CHAR(64) NULL;
ALTER TABLE reports ADD COLUMN approval_reference VARCHAR(80) NULL, ADD COLUMN approval_sha256 CHAR(64) NULL;
