-- M1 阶段开关与工具版本（mcp-bridge 流）。各阶段独立开关，默认关闭（docs/33 §3）。
-- 服务启动时按配置同步该行（cn.zhishen.contracts.mcp.McpSettingsService），配置默认 false。
CREATE TABLE mcp_settings (
  id TINYINT PRIMARY KEY,
  m1_enabled INT NOT NULL DEFAULT 0,
  m2_enabled INT NOT NULL DEFAULT 0,
  m3_enabled INT NOT NULL DEFAULT 0,
  bridge_version VARCHAR(50) NOT NULL DEFAULT '',
  updated_at DATETIME NOT NULL
) ENGINE=InnoDB;

INSERT INTO mcp_settings(id, m1_enabled, m2_enabled, m3_enabled, bridge_version, updated_at)
VALUES(1, 0, 0, 0, '', UTC_TIMESTAMP());
