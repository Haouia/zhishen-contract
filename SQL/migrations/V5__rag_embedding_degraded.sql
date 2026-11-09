-- ============================================================================
-- V5：知识库版本记录索引降级标识（M2-2 真实嵌入与版本记录）
--
-- 背景：Embedder 在 sentence-transformers / bge 不可用时降级为字符计数嵌入，
-- 该降级必须持久化到 knowledge_base_version，禁止冒充真实 bge 索引作为验收证据。
-- 同时 embedding_model / embedding_model_version 由构建结果（Python 实际加载）回填，
-- 覆盖创建时客户端传入的占位值。
-- ============================================================================

ALTER TABLE knowledge_base_version
    ADD COLUMN index_degraded TINYINT(1) NOT NULL DEFAULT 0,
    ADD CONSTRAINT chk_kbv_degraded CHECK (index_degraded IN (0,1));
