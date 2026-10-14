-- Historical completed tasks deliberately do not create durable access.
-- Pending tasks retain temporary read access until their decision is saved.
CREATE TABLE contract_members (
 contract_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 role VARCHAR(16) NOT NULL DEFAULT 'viewer', active INT NOT NULL DEFAULT 1,
 granted_by BIGINT NOT NULL, granted_at DATETIME NOT NULL,
 revoked_by BIGINT, revoked_at DATETIME,
 PRIMARY KEY(contract_id,user_id),
 INDEX members_user(user_id,active,contract_id),
 FOREIGN KEY(contract_id) REFERENCES contracts(id) ON DELETE CASCADE,
 FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
 FOREIGN KEY(granted_by) REFERENCES users(id),
 FOREIGN KEY(revoked_by) REFERENCES users(id),
 CONSTRAINT member_role CHECK(role='viewer'),
 CONSTRAINT member_active CHECK(active IN (0,1))
) ENGINE=InnoDB;
