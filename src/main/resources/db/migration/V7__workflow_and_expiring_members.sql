ALTER TABLE contract_members ADD COLUMN expires_at DATETIME NULL;
ALTER TABLE tasks DROP CHECK task_status;
ALTER TABLE tasks ADD CONSTRAINT task_status CHECK(status IN ('pending','approved','changes_requested','cancelled'));
ALTER TABLE tasks ADD INDEX tasks_version(version_id,status);
ALTER TABLE tasks DROP INDEX version_id;
ALTER TABLE tasks ADD COLUMN prior_status VARCHAR(24) NOT NULL DEFAULT 'draft';
CREATE INDEX contracts_status_updated ON contracts(status,updated_at,id);
CREATE TABLE task_events (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,task_id BIGINT NOT NULL,actor_id BIGINT NOT NULL,
 action VARCHAR(24) NOT NULL,reason VARCHAR(500) NOT NULL,created_at DATETIME NOT NULL,
 FOREIGN KEY(task_id) REFERENCES tasks(id) ON DELETE CASCADE,
 FOREIGN KEY(actor_id) REFERENCES users(id),INDEX task_events_task(task_id,id)
) ENGINE=InnoDB;
