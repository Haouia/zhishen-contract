ALTER TABLE review_requests MODIFY COLUMN user_id BIGINT NULL, ADD COLUMN user_recovery_id CHAR(36) NULL;
UPDATE review_requests q LEFT JOIN users u ON u.id=q.user_id SET q.user_recovery_id=u.recovery_id;
ALTER TABLE model_bill_records ADD COLUMN reason_text_missing BOOLEAN NOT NULL DEFAULT FALSE;
