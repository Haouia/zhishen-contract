-- ============================================================================
-- 智审合同 MySQL 数据库
-- 00：创建数据库（只需执行一次）
--
-- 执行方式（Windows cmd / PowerShell / Git Bash 均可）：
--   mysql -u root -p --default-character-set=utf8mb4 < 00_create_database.sql
--
-- 数据库结构与参考数据由 migrations/ 下的 Flyway 脚本创建：
--   V1__init_schema.sql
--   V2__reference_data.sql
--   V3__reporting_views.sql
-- ============================================================================

SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS contract_review
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_0900_ai_ci;

-- ----------------------------------------------------------------------------
-- 可选：创建应用账号。
-- 注意：
--   1. 必须把 CHANGE_ME_STRONG_PASSWORD 替换为强密码，不要把真实密码提交到仓库。
--   2. 应用账号只需 DML 权限；Flyway/迁移账号另行授予 DDL 权限。
--   3. 首版本机单用户部署，默认只监听本机，不要开放公网。
-- ----------------------------------------------------------------------------
-- CREATE USER IF NOT EXISTS 'contract_app'@'localhost'
--     IDENTIFIED BY 'CHANGE_ME_STRONG_PASSWORD';
-- GRANT SELECT, INSERT, UPDATE, DELETE ON contract_review.* TO 'contract_app'@'localhost';
-- FLUSH PRIVILEGES;
