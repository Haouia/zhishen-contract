-- M1 授权与调用审计（mcp-bridge 流）。只新增，不改 V1–V19。
-- 授权校验依赖 sessions 存活联查 + users.recovery_id 比对：
--   会话退出/密码重置（删 sessions）→ 立即失效；数据库恢复（恢复程序清空 sessions 且 recovery_id 变化）→ 全部作废；普通重启保留尚有效授权。
CREATE TABLE mcp_authorizations (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  user_recovery_id CHAR(36) NULL,
  session_token_hash CHAR(64) COLLATE ascii_bin NOT NULL,
  client_label VARCHAR(120) NOT NULL,
  purpose VARCHAR(500) NOT NULL,
  token_hash CHAR(64) COLLATE ascii_bin NOT NULL UNIQUE,
  tools JSON NOT NULL,
  scope JSON NOT NULL,
  metadata_only INT NOT NULL DEFAULT 1,
  body_enabled INT NOT NULL DEFAULT 0,
  reports_enabled INT NOT NULL DEFAULT 0,
  proposals_enabled INT NOT NULL DEFAULT 0,
  expires_at DATETIME NOT NULL,
  revoked_at DATETIME NULL,
  revoked_by BIGINT NULL,
  last_used_at DATETIME NULL,
  created_at DATETIME NOT NULL,
  FOREIGN KEY(user_id) REFERENCES users(id),
  INDEX mcp_auth_token(token_hash),
  INDEX mcp_auth_user(user_id),
  INDEX mcp_auth_expiry(expires_at)
) ENGINE=InnoDB;

CREATE TABLE mcp_audit (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  authorization_id BIGINT NOT NULL,
  tool_name VARCHAR(40) NOT NULL,
  target_ref VARCHAR(160) NOT NULL DEFAULT '',
  status VARCHAR(24) NOT NULL,
  error_code VARCHAR(64) NULL,
  request_hash CHAR(64) NULL,
  created_at DATETIME NOT NULL,
  FOREIGN KEY(authorization_id) REFERENCES mcp_authorizations(id),
  INDEX mcp_audit_auth(authorization_id, created_at)
) ENGINE=InnoDB;
