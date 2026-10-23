ALTER TABLE users ADD COLUMN recovery_id CHAR(36) NULL;
UPDATE users SET recovery_id=UUID() WHERE recovery_id IS NULL;
ALTER TABLE users MODIFY COLUMN recovery_id CHAR(36) NOT NULL DEFAULT (UUID());
ALTER TABLE users ADD UNIQUE KEY user_recovery_id (recovery_id);
ALTER TABLE review_attempts ADD COLUMN user_recovery_id CHAR(36) NULL, ADD COLUMN contract_recovery_id CHAR(36) NULL;
UPDATE review_attempts a LEFT JOIN users u ON u.id=a.user_id LEFT JOIN contracts c ON c.id=a.contract_id_snapshot
 SET a.user_recovery_id=u.recovery_id,a.contract_recovery_id=c.recovery_id;
ALTER TABLE model_bill_records ADD COLUMN actor_recovery_id CHAR(36) NULL, ADD COLUMN reason_sha256 CHAR(64) NULL;
UPDATE model_bill_records b LEFT JOIN users u ON u.id=b.actor_id SET b.actor_recovery_id=u.recovery_id,b.reason_sha256=SHA2(b.reason,256);
-- Historical usage must survive a missing post-backup account without inventing credentials.
ALTER TABLE model_daily_usage DROP FOREIGN KEY model_daily_usage_ibfk_1;
ALTER TABLE model_daily_usage ADD COLUMN user_recovery_id CHAR(36) NULL;
UPDATE model_daily_usage m LEFT JOIN users u ON u.id=m.user_id SET m.user_recovery_id=u.recovery_id;
ALTER TABLE pilot_instance
 ADD COLUMN model_journal_sequence BIGINT NOT NULL DEFAULT 0,
 ADD COLUMN model_journal_sha256 CHAR(64) NOT NULL DEFAULT '0000000000000000000000000000000000000000000000000000000000000000',
 ADD COLUMN model_recovery_counters_ready BOOLEAN NOT NULL DEFAULT TRUE,
 ADD COLUMN model_recovery_file_sha256 CHAR(64) NULL;
