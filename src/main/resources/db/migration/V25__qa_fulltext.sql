CREATE TABLE qa_paragraph_index (
    version_id BIGINT NOT NULL,
    contract_id BIGINT NOT NULL,
    paragraph_no INT NOT NULL,
    content TEXT NOT NULL,
    indexed_at DATETIME NOT NULL,
    PRIMARY KEY(version_id,paragraph_no),
    FULLTEXT KEY qa_paragraph_ft(content) WITH PARSER ngram
) ENGINE=InnoDB;

CREATE TABLE qa_index_state (
    version_id BIGINT PRIMARY KEY,
    content_hash CHAR(64) NOT NULL,
    paragraph_count INT NOT NULL,
    indexed_at DATETIME NOT NULL
) ENGINE=InnoDB;
