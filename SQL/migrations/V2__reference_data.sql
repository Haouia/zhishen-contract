-- ============================================================================
-- 智审合同 MySQL 数据库
-- V2：基础参考数据
--
-- 说明：
--   1. 只写入系统运行所需的规则、模型配置、引导知识库、官方来源登记和预算账户。
--   2. 不写入任何虚构法规、虚假评测资料或真实合同。
--   3. 真实模型、法律 MCP、官方网页默认关闭；启用前必须配置凭证、预算与允许清单。
-- ============================================================================

SET NAMES utf8mb4;
SET time_zone = '+00:00';

-- ----------------------------------------------------------------------------
-- 1. 审查规则版本与五项规则（内容与 contract_agent/rules.json 一致）
--    版本标签：service-provider-v1
--    规范化 JSON SHA-256：ef2079cc058cbdf2234d7b6d234f1d9d2d61a8ebb087352673242762eba58a8c
-- ----------------------------------------------------------------------------
INSERT INTO review_rule_version
    (id, version_label, scope, content_sha256, status, created_by, activated_at)
VALUES
    ('bbbbbbbb-0000-4000-8000-000000000001',
     'service-provider-v1',
     '技术服务承接方的商业风险清单；不是法律意见或法条解释。主体由用户确认，不按甲乙方推断。',
     'ef2079cc058cbdf2234d7b6d234f1d9d2d61a8ebb087352673242762eba58a8c',
     'ACTIVE',
     'seed',
     CURRENT_TIMESTAMP(3));

INSERT INTO review_rule
    (rule_version_id, rule_id, rule_name, check_text, boundary_text, revision_text, seq_no)
VALUES
    ('bbbbbbbb-0000-4000-8000-000000000001', 'PAYMENT', '付款条件',
     '检查金额、付款触发条件与明确期限。关注无限期等待、单方满意、上游回款后才付款、相互矛盾的付款约定。',
     '已明确的付款安排不因金额大小本身判风险；没有付款条款为缺失，存在但含义不清为无法确定。',
     '保留已约定金额；补充客观付款触发和明确期限，新增事实用待确认占位。',
     1),
    ('bbbbbbbb-0000-4000-8000-000000000001', 'DELIVERY', '交付范围',
     '检查交付成果、范围、时间及变更机制；关注无限增项、无范围附件或单方无限变更。',
     '明确的成果清单与需双方确认的变更机制可判本项未发现问题；引用缺失附件时不能推断附件内容。',
     '明确交付清单及变更协商流程，不能编造项目事实。',
     2),
    ('bbbbbbbb-0000-4000-8000-000000000001', 'ACCEPTANCE', '验收机制',
     '检查验收标准、反馈期限及争议处理；关注纯主观满意、无限期验收和无限次免费修改。',
     '约定客观标准、期限和反馈机制时按原文判断；不同段落冲突不能只选有利条款。',
     '建议客观标准、限期反馈和明确修改范围，缺少期限用待确认占位。',
     3),
    ('bbbbbbbb-0000-4000-8000-000000000001', 'IP', '知识产权',
     '检查成果权属、转移条件、既有技术及第三方材料边界；关注未付款即转移、既有技术一并无条件转让。',
     '不默认所有成果都属于某方，不将商业偏好表述为法律强制要求。',
     '区分本项目成果与既有技术，结合付款明确授权或转移条件。',
     4),
    ('bbbbbbbb-0000-4000-8000-000000000001', 'LIABILITY', '责任限制',
     '检查责任范围、赔偿上限、间接损失及双方义务；关注无限赔偿、一方承担全部第三方责任。',
     '只评价商业风险，不判断条款是否违法或必然无效；上限合理性未有事实支持时说明限制。',
     '提出可协商的责任范围与上限，新增上限金额用待确认占位。',
     5);

-- ----------------------------------------------------------------------------
-- 2. 模型配置
--    真实模型默认禁用；价格未知时保持 NULL，不写 0。
-- ----------------------------------------------------------------------------
INSERT INTO model_profile
    (id, profile_code, provider, model_name, model_version, mode,
     is_enabled, is_paid, input_price_micro_per_million, output_price_micro_per_million, currency, notes)
VALUES
    ('aaaaaaaa-0000-4000-8000-000000000001',
     'offline-dummy', 'OFFLINE_DUMMY', 'deterministic-dummy', 'v1', 'OFFLINE_DUMMY',
     1, 0, NULL, NULL, NULL,
     '离线确定性模型替身：仅用于测试或指定样本演示，界面必须持续标识，不得对任意合同伪装真实审查。'),
    ('aaaaaaaa-0000-4000-8000-000000000002',
     'qwen-placeholder', 'QWEN', 'qwen-plus', NULL, 'LIVE',
     0, 1, NULL, NULL, NULL,
     '通义千问占位配置。真实启用前需确认凭证、预算、具体模型版本与单价，并完成冒烟验证。'),
    ('aaaaaaaa-0000-4000-8000-000000000003',
     'deepseek-placeholder', 'DEEPSEEK', 'deepseek-chat', NULL, 'LIVE',
     0, 1, NULL, NULL, NULL,
     'DeepSeek 占位配置。真实启用前需确认凭证、预算、具体模型版本与单价，并完成冒烟验证。');

-- ----------------------------------------------------------------------------
-- 3. 引导知识库版本
--    这是“空集合”引导版本，用于系统启动和离线演示，不代表真实资料索引已完成。
--    真实资料的嵌入模型制品版本必须在构建真实索引时记录。
-- ----------------------------------------------------------------------------
INSERT INTO knowledge_base_version
    (id, version_label, status, embedding_model, embedding_model_version,
     chunk_config, retrieval_config, snapshot_count, chunk_count, chroma_collection,
     index_built_at, validation_status, validation_details, activated_at, activated_by, created_by)
VALUES
    ('cccccccc-0000-4000-8000-000000000001',
     'kb-bootstrap-empty-v1',
     'ACTIVE',
     'BAAI/bge-small-zh-v1.5',
     'bootstrap-empty-not-indexed',
     '{"max_tokens":384,"overlap_tokens":64,"tokenizer":"model-tokenizer","split_by":["paragraph","article"]}',
     '{"strategy":"hybrid","bm25_enabled":true,"vector_enabled":true,"fused_top_k":5,"cache":"redis","cache_key_version":"v1"}',
     0,
     0,
     'kb_bootstrap_empty_v1',
     CURRENT_TIMESTAMP(3),
     'PASSED',
     '{"bootstrap":true,"snapshot_count":0,"note":"空知识库引导版本；不代表真实资料索引或真实模型评测已完成"}',
     CURRENT_TIMESTAMP(3),
     'seed',
     'seed');

-- ----------------------------------------------------------------------------
-- 4. 官方来源登记
--    默认禁用。启用前必须补充 allowed_path_pattern、抓取大小、超时和频次限制。
-- ----------------------------------------------------------------------------
INSERT INTO official_source_registry
    (id, source_code, name, domain, base_url, allowed_path_pattern,
     issuing_authority, is_enabled, check_interval_hours, notes)
VALUES
    ('dddddddd-0000-4000-8000-000000000001',
     'npc-flk', '国家法律法规数据库', 'flk.npc.gov.cn', 'https://flk.npc.gov.cn/',
     NULL, '全国人民代表大会常务委员会', 0, 24,
     '仅登记，不抓取。启用前必须配置允许路径、正文获取规则和批次限制。'),
    ('dddddddd-0000-4000-8000-000000000002',
     'gov-cn', '中国政府网', 'www.gov.cn', 'https://www.gov.cn/',
     NULL, '国务院', 0, 24,
     '仅登记，不抓取。启用前必须配置允许路径、正文获取规则和批次限制。'),
    ('dddddddd-0000-4000-8000-000000000003',
     'court-cn', '最高人民法院', 'www.court.gov.cn', 'https://www.court.gov.cn/',
     NULL, '最高人民法院', 0, 24,
     '仅登记，不抓取。启用前必须配置允许路径、正文获取规则和批次限制。');

-- ----------------------------------------------------------------------------
-- 5. 本机预算账户
--    预算上限未知时保持 NULL；未知费用通过 external_call.cost_known=0 和计数体现。
-- ----------------------------------------------------------------------------
INSERT INTO budget_account (id, currency) VALUES (1, 'CNY');
