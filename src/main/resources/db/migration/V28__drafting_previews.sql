-- R3 正文预览：绑定事实快照（docs/37 §2.10）
CREATE TABLE drafting_previews (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  session_id BIGINT NOT NULL,
  fact_snapshot_hash CHAR(64) COLLATE ascii_bin NOT NULL,
  fact_snapshot MEDIUMTEXT NOT NULL,
  content MEDIUMTEXT NOT NULL,
  rule_version VARCHAR(32) NOT NULL,
  created_at DATETIME NOT NULL,
  FOREIGN KEY(session_id) REFERENCES drafting_sessions(id) ON DELETE CASCADE,
  INDEX drafting_previews_session(session_id, id)
) ENGINE=InnoDB;
