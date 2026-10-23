ALTER TABLE users
 ADD COLUMN credential_reset_required INT NOT NULL DEFAULT 0,
 ADD CONSTRAINT recovery_credential_state CHECK (credential_reset_required IN (0,1));
