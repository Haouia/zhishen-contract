-- ============================================================================
-- V4：运行入队序号（agent_run.queue_position）的原子分配
--
-- 背景：原实现用 `INSERT ... SELECT COALESCE(MAX(queue_position),0)+1 FROM agent_run
--       WHERE status='QUEUED'` 分配 queue_position，存在两个问题：
--       1) WHERE status='QUEUED' 使 run 离开队列后序号回绕（串行下也重复）；
--       2) MySQL REPEATABLE READ 下 INSERT...SELECT 的 MAX 是快照读，并发下多事务
--          读到同一 MAX，产生重复 queue_position。
--
-- 修复：独立序列表 agent_run_sequence，单行 `UPDATE ... LAST_INSERT_ID(next_value+1)`
--       借助行锁 + LAST_INSERT_ID 在同一连接内原子递增，保证全局唯一单调。
--       初始值从现有 agent_run 的最大 queue_position + 1 开始，避免与存量冲突。
-- ============================================================================

CREATE TABLE agent_run_sequence (
    seq_name   VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    next_value INT UNSIGNED NOT NULL,
    PRIMARY KEY (seq_name)
) ENGINE=InnoDB;

INSERT INTO agent_run_sequence (seq_name, next_value)
SELECT 'queue_position', COALESCE(MAX(queue_position), 0) + 1 FROM agent_run;
