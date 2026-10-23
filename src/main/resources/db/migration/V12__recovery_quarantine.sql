ALTER TABLE pilot_instance
 ADD COLUMN instance_id CHAR(36),
 ADD COLUMN recovery_state VARCHAR(16) NOT NULL DEFAULT 'ready',
 ADD COLUMN recovery_reference VARCHAR(80),
 ADD COLUMN reconciled_at DATETIME,
 ADD CONSTRAINT pilot_recovery_state CHECK (recovery_state IN ('ready','required','reconciled'));
