-- 单实例 Java 升级时，将旧版本遗留的构建中记录交回重试入口。
UPDATE knowledge_base_version
   SET status = 'FAILED', failure_reason = '升级时发现未完成的索引构建，可重试'
 WHERE status = 'BUILDING';

-- 旧的单独审批只写快照发布信息。仅补未封存版本的成员，避免改动已建立的索引。
INSERT INTO knowledge_base_version_item (kb_version_id, snapshot_id, snapshot_content_sha256)
SELECT s.published_kb_version_id, s.id, s.content_sha256
  FROM knowledge_snapshot s
  JOIN knowledge_base_version v ON v.id = s.published_kb_version_id
  LEFT JOIN knowledge_base_version_item i ON i.kb_version_id = v.id AND i.snapshot_id = s.id
 WHERE s.publish_status = 'PUBLISHED' AND v.status IN ('DRAFT', 'FAILED') AND i.snapshot_id IS NULL;
