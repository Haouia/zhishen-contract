CREATE TABLE qa_scope_changes (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    old_scope TEXT NOT NULL,
    new_scope TEXT NOT NULL,
    confirmed TINYINT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL,
    FOREIGN KEY(session_id) REFERENCES qa_sessions(id) ON DELETE CASCADE,
    INDEX qa_scope_changes_session(session_id,id)
) ENGINE=InnoDB;
