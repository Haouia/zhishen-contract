-- Cost snapshots are independent of deletable contracts and requests.
CREATE TABLE model_cost_ledger (
 attempt_id BIGINT PRIMARY KEY,user_id BIGINT NOT NULL,usage_date DATE NOT NULL,
 currency CHAR(3) NOT NULL DEFAULT 'CNY',input_price DECIMAL(16,6) NOT NULL,output_price DECIMAL(16,6) NOT NULL,
 reserved_amount DECIMAL(18,8) NOT NULL,estimated_amount DECIMAL(18,8),actual_amount DECIMAL(18,8),
 status VARCHAR(24) NOT NULL,created_at DATETIME NOT NULL,updated_at DATETIME NOT NULL,
 INDEX cost_user_day(user_id,usage_date),
 CONSTRAINT cost_status CHECK(status IN ('RESERVED','ESTIMATED','UNRESOLVED','RECONCILED')),
 CONSTRAINT cost_nonnegative CHECK(reserved_amount>=0 AND (estimated_amount IS NULL OR estimated_amount>=0) AND (actual_amount IS NULL OR actual_amount>=0))
) ENGINE=InnoDB;
CREATE TABLE model_bill_records (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,attempt_id BIGINT NOT NULL UNIQUE,
 reference VARCHAR(100) COLLATE utf8mb4_bin NOT NULL UNIQUE,amount DECIMAL(18,8) NOT NULL,
 reason VARCHAR(500) NOT NULL,actor_id BIGINT NOT NULL,created_at DATETIME NOT NULL,
 CONSTRAINT bill_nonnegative CHECK(amount>=0)
) ENGINE=InnoDB;
