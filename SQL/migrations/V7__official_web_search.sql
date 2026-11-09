-- ----------------------------------------------------------------------------
-- V7：官方网页抓取（阶段⑥ M5，AC-EXT-006）
-- 补查第三腿：本地 → 法律 MCP → 官方网页。采用「直接抓取」模式（无付费搜索凭证）：
-- 只访问登记并启用的官方来源，搜索经 search_url（含 {query} 占位）直接 HTTP 抓取，
-- 正文获取经 fetch 校验域名 + allowed_path_pattern。临时资料标 UNVERIFIED，不自动发布。
-- ----------------------------------------------------------------------------

-- 1. official_source_registry 增加 search_url（搜索 URL 模板，{query} 占位；NULL=仅正文直取）
ALTER TABLE official_source_registry
    ADD COLUMN search_url varchar(1000) NULL AFTER allowed_path_pattern;

-- 2. 补充司法部来源（第 4 个登记来源）
INSERT INTO official_source_registry
    (id, source_code, name, domain, base_url, allowed_path_pattern, search_url,
     issuing_authority, is_enabled, check_interval_hours, notes)
VALUES
    ('dddddddd-0000-4000-8000-000000000004',
     'moj-cn', '司法部', 'www.moj.gov.cn', 'https://www.moj.gov.cn/',
     NULL, 'https://www.moj.gov.cn/so/search.shtml?keyword={query}',
     '司法部', 0, 24,
     '直接抓取（无付费搜索凭证）；搜索/正文接口随站点调整可能失效，失败如实记 OFFICIAL_WEB_*。');

-- 3. 为已有 3 个来源补 search_url（best-effort；站改版后可能失效，失败不阻塞本地问答）
UPDATE official_source_registry
   SET search_url = 'https://sousuo.www.gov.cn/sousuo/search.shtml?searchWord={query}',
       is_enabled = 1
 WHERE source_code = 'gov-cn';

UPDATE official_source_registry
   SET search_url = 'https://www.court.gov.cn/search.html?keyword={query}',
       is_enabled = 1
 WHERE source_code = 'court-cn';

-- 国家法律法规数据库为 SPA（fl.html），无稳定 GET 搜索端点，仅保留正文直取（search_url=NULL）
UPDATE official_source_registry
   SET search_url = NULL, is_enabled = 1
 WHERE source_code = 'npc-flk';

-- 司法部启用
UPDATE official_source_registry SET is_enabled = 1 WHERE source_code = 'moj-cn';
