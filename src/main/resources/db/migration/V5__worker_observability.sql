-- Operational telemetry only; this table never grants or renews request leases.
CREATE TABLE review_worker_health (
    worker_id VARCHAR(100) PRIMARY KEY,
    started_at DATETIME NOT NULL,
    last_seen_at DATETIME NOT NULL,
    last_success_at DATETIME NULL,
    active_count INT NOT NULL DEFAULT 0,
    max_concurrent INT NOT NULL,
    consecutive_failures INT NOT NULL DEFAULT 0,
    last_error_code VARCHAR(64) NULL,
    last_error_at DATETIME NULL,
    INDEX worker_seen(last_seen_at)
) ENGINE=InnoDB;
