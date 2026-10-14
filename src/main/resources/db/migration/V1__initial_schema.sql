CREATE TABLE users (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, username VARCHAR(40) COLLATE utf8mb4_bin NOT NULL UNIQUE,
 name VARCHAR(50) NOT NULL, password VARCHAR(256) NOT NULL,
 role VARCHAR(16) NOT NULL, active INT NOT NULL DEFAULT 1, created_at DATETIME NOT NULL,
 CONSTRAINT user_role CHECK (role IN ('admin','member','reviewer'))
) ENGINE=InnoDB;
CREATE TABLE sessions (
 token CHAR(64) COLLATE ascii_bin PRIMARY KEY, user_id BIGINT NOT NULL,
 csrf VARCHAR(64) NOT NULL, expires BIGINT NOT NULL,
 INDEX sessions_user(user_id), INDEX sessions_expiry(expires),
 FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;
CREATE TABLE projects (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, owner_id BIGINT NOT NULL,
 name VARCHAR(80) NOT NULL, description VARCHAR(500) NOT NULL DEFAULT '', created_at DATETIME NOT NULL,
 FOREIGN KEY(owner_id) REFERENCES users(id), INDEX projects_owner(owner_id)
) ENGINE=InnoDB;
CREATE TABLE contracts (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, owner_id BIGINT NOT NULL, project_id BIGINT,
 title VARCHAR(120) NOT NULL, counterparty VARCHAR(120) NOT NULL DEFAULT '', category VARCHAR(24) NOT NULL,
 status VARCHAR(24) NOT NULL DEFAULT 'draft', created_at DATETIME NOT NULL, updated_at DATETIME NOT NULL,
 FOREIGN KEY(owner_id) REFERENCES users(id), FOREIGN KEY(project_id) REFERENCES projects(id),
 INDEX contracts_owner(owner_id,updated_at),
 CONSTRAINT contract_status CHECK(status IN ('draft','reviewed','in_review','approved','changes_requested','archived'))
) ENGINE=InnoDB;
CREATE TABLE versions (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, contract_id BIGINT NOT NULL, number INT NOT NULL,
 content MEDIUMTEXT NOT NULL, note VARCHAR(300) NOT NULL DEFAULT '', created_at DATETIME NOT NULL,
 UNIQUE(contract_id,number), FOREIGN KEY(contract_id) REFERENCES contracts(id) ON DELETE CASCADE
) ENGINE=InnoDB;
CREATE TABLE reports (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, contract_id BIGINT NOT NULL, version_id BIGINT NOT NULL UNIQUE,
 output JSON NOT NULL, sample_id VARCHAR(8) NOT NULL, mode VARCHAR(16) NOT NULL DEFAULT 'mock', created_at DATETIME NOT NULL,
 FOREIGN KEY(contract_id) REFERENCES contracts(id) ON DELETE CASCADE,
 FOREIGN KEY(version_id) REFERENCES versions(id) ON DELETE CASCADE
) ENGINE=InnoDB;
CREATE TABLE tasks (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, contract_id BIGINT NOT NULL, version_id BIGINT NOT NULL UNIQUE,
 assignee_id BIGINT NOT NULL, creator_id BIGINT NOT NULL, title VARCHAR(150) NOT NULL,
 due_date DATE NOT NULL, status VARCHAR(24) NOT NULL DEFAULT 'pending', decision VARCHAR(1000) NOT NULL DEFAULT '',
 created_at DATETIME NOT NULL, completed_at DATETIME,
 FOREIGN KEY(contract_id) REFERENCES contracts(id) ON DELETE CASCADE,
 FOREIGN KEY(version_id) REFERENCES versions(id) ON DELETE CASCADE,
 FOREIGN KEY(assignee_id) REFERENCES users(id), FOREIGN KEY(creator_id) REFERENCES users(id),
 INDEX tasks_assignee(assignee_id,status), CONSTRAINT task_status CHECK(status IN ('pending','approved','changes_requested'))
) ENGINE=InnoDB;
CREATE TABLE comments (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, contract_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 content VARCHAR(1000) NOT NULL, created_at DATETIME NOT NULL,
 FOREIGN KEY(contract_id) REFERENCES contracts(id) ON DELETE CASCADE, FOREIGN KEY(user_id) REFERENCES users(id)
) ENGINE=InnoDB;
CREATE TABLE notifications (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, user_id BIGINT NOT NULL, contract_id BIGINT,
 title VARCHAR(240) NOT NULL, is_read INT NOT NULL DEFAULT 0, created_at DATETIME NOT NULL,
 FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE,
 FOREIGN KEY(contract_id) REFERENCES contracts(id) ON DELETE CASCADE, INDEX notifications_user(user_id,is_read)
) ENGINE=InnoDB;
CREATE TABLE audit (
 id BIGINT PRIMARY KEY AUTO_INCREMENT, user_id BIGINT, action VARCHAR(100) NOT NULL,
 target VARCHAR(100) NOT NULL, created_at DATETIME NOT NULL, FOREIGN KEY(user_id) REFERENCES users(id)
) ENGINE=InnoDB;
CREATE TABLE favorites (
 user_id BIGINT NOT NULL, sample_id VARCHAR(8) NOT NULL, PRIMARY KEY(user_id,sample_id),
 FOREIGN KEY(user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;
