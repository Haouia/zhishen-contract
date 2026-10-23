-- R3 幂等保存 + 来源扩展（docs/37 §2.10；不修改 V9/V11 原文件，仅增量约束演化）
CREATE TABLE drafting_saves (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  session_id BIGINT NOT NULL,
  client_token CHAR(64) COLLATE ascii_bin NOT NULL,
  preview_id BIGINT NOT NULL,
  contract_id BIGINT NOT NULL,
  version_id BIGINT NOT NULL,
  created_at DATETIME NOT NULL,
  FOREIGN KEY(session_id) REFERENCES drafting_sessions(id) ON DELETE CASCADE,
  FOREIGN KEY(preview_id) REFERENCES drafting_previews(id),
  FOREIGN KEY(contract_id) REFERENCES contracts(id),
  FOREIGN KEY(version_id) REFERENCES versions(id),
  UNIQUE KEY drafting_saves_idem(session_id, client_token)
) ENGINE=InnoDB;

-- V11 的 source_channel CHECK 增量扩展：新增 'drafting' 来源（V11 文件本身不动）
ALTER TABLE contracts DROP CHECK contract_source_channel;
ALTER TABLE contracts ADD CONSTRAINT contract_source_channel
  CHECK (source_channel IS NULL OR source_channel IN ('manual','docx','drafting'));

-- 上传原件与项目生成文件分开管理的预留标识：现有行全部视为上传原件，导入流程零改动
ALTER TABLE contract_files
  ADD COLUMN source_kind VARCHAR(16) NOT NULL DEFAULT 'uploaded',
  ADD CONSTRAINT contract_files_source_kind CHECK (source_kind IN ('uploaded','generated'));
