CREATE TABLE user_invitations (
 user_id BIGINT PRIMARY KEY,
 token_hash CHAR(64) COLLATE ascii_bin NOT NULL UNIQUE,
 issued_by BIGINT NOT NULL,
 created_at DATETIME NOT NULL,
 expires_at DATETIME NOT NULL,
 consumed_at DATETIME NULL,
 revoked_at DATETIME NULL,
 FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
 FOREIGN KEY(issued_by) REFERENCES users(id) ON DELETE CASCADE,
 INDEX invitation_expiry(expires_at)
) ENGINE=InnoDB;
