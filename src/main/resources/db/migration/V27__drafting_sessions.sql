-- R3 对话式起草：会话、消息、事实清单、事实修订历史（docs/37 §2.10）
CREATE TABLE drafting_sessions (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  owner_id BIGINT NOT NULL,
  contract_type VARCHAR(24) NOT NULL,
  my_role VARCHAR(16) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'active',
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  FOREIGN KEY(owner_id) REFERENCES users(id),
  INDEX drafting_sessions_owner(owner_id, updated_at),
  CONSTRAINT drafting_session_status CHECK (status IN ('active','confirmed','saved','cancelled'))
) ENGINE=InnoDB;

CREATE TABLE drafting_messages (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  session_id BIGINT NOT NULL,
  kind VARCHAR(16) NOT NULL,
  content TEXT NOT NULL,
  created_at DATETIME NOT NULL,
  FOREIGN KEY(session_id) REFERENCES drafting_sessions(id) ON DELETE CASCADE,
  INDEX drafting_messages_session(session_id, id),
  CONSTRAINT drafting_message_kind CHECK (kind IN ('user','assistant','system'))
) ENGINE=InnoDB;

CREATE TABLE drafting_facts (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  session_id BIGINT NOT NULL,
  fact_key VARCHAR(40) NOT NULL,
  label VARCHAR(40) NOT NULL,
  kind VARCHAR(16) NOT NULL,
  value TEXT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'missing',
  note VARCHAR(500) NOT NULL DEFAULT '',
  updated_at DATETIME NOT NULL,
  FOREIGN KEY(session_id) REFERENCES drafting_sessions(id) ON DELETE CASCADE,
  UNIQUE KEY drafting_facts_session_key(session_id, fact_key),
  CONSTRAINT drafting_fact_kind CHECK (kind IN ('TEXT','AMOUNT','DATE','ARRANGEMENT')),
  CONSTRAINT drafting_fact_status CHECK (status IN ('missing','filled','conflict','skipped'))
) ENGINE=InnoDB;

CREATE TABLE drafting_fact_revisions (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  session_id BIGINT NOT NULL,
  fact_key VARCHAR(40) NOT NULL,
  old_value TEXT NULL,
  new_value TEXT NULL,
  created_at DATETIME NOT NULL,
  FOREIGN KEY(session_id) REFERENCES drafting_sessions(id) ON DELETE CASCADE,
  INDEX drafting_fact_revisions_session(session_id, id)
) ENGINE=InnoDB;
