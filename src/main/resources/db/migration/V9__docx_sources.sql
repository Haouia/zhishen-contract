CREATE TABLE contract_files (
 version_id BIGINT PRIMARY KEY,
 contract_id BIGINT NOT NULL,
 uploader_id BIGINT NOT NULL,
 original_name VARCHAR(255) NOT NULL,
 size_bytes INT NOT NULL,
 sha256 CHAR(64) COLLATE ascii_bin NOT NULL,
 content MEDIUMBLOB NOT NULL,
 created_at DATETIME NOT NULL,
 FOREIGN KEY(version_id) REFERENCES versions(id) ON DELETE CASCADE,
 FOREIGN KEY(contract_id) REFERENCES contracts(id) ON DELETE CASCADE,
 FOREIGN KEY(uploader_id) REFERENCES users(id),
 INDEX contract_files_contract(contract_id)
) ENGINE=InnoDB;
