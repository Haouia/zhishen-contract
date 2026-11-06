package com.contractreview.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 配置与规则聚合 Repository（JdbcClient 手写 SQL）。
 *
 * <p>负责表：{@code model_profile}、{@code review_rule_version}、{@code review_rule}、
 * {@code budget_account}。</p>
 *
 * <p>不变量（§7.1）：同一时刻至多一个 ACTIVE 规则版本（生成列+唯一索引）；
 * 规则版本固定 service-provider-v1（阶段①已冻结）；真实模型默认禁用、单价未知为 NULL。</p>
 */
@Repository
public class ConfigRepository {

    public record ModelProfile(String id, String profileCode, String provider,
            String modelName, String mode, boolean enabled) {}

    public record BudgetAccount(long reservedMicro, long spentMicro, Long limitMicro, int unknownCostCalls) {}

    public record Rule(String ruleId, String ruleName, String checkText, String boundaryText, String revisionText) {}

    private final JdbcClient db;

    public ConfigRepository(JdbcClient db) {
        this.db = db;
    }

    /** 按 id 查模型配置（判断 provider/mode/enabled，服务端绑定）。 */
    public Optional<ModelProfile> findModelById(String id) {
        return db.sql("""
                SELECT id, profile_code, provider, model_name, mode, is_enabled
                  FROM model_profile
                 WHERE id = :id
                """)
                .param("id", id)
                .query((rs, i) -> new ModelProfile(
                        rs.getString("id"),
                        rs.getString("profile_code"),
                        rs.getString("provider"),
                        rs.getString("model_name"),
                        rs.getString("mode"),
                        rs.getBoolean("is_enabled")))
                .optional();
    }

    /** 预算账户单例（id=1）加行锁，串行化预留/释放/结算。 */
    public Optional<BudgetAccount> findBudgetAccountForUpdate() {
        return db.sql("""
                SELECT reserved_micro, spent_micro, budget_limit_micro, unknown_cost_calls
                  FROM budget_account
                 WHERE id = 1
                 FOR UPDATE
                """)
                .query((rs, i) -> new BudgetAccount(
                        rs.getLong("reserved_micro"),
                        rs.getLong("spent_micro"),
                        nullableLong(rs.getObject("budget_limit_micro")),
                        rs.getInt("unknown_cost_calls")))
                .optional();
    }

    /** 当前 ACTIVE 规则版本 id（生成列+唯一索引保证至多一个）。 */
    public Optional<String> findActiveRuleVersionId() {
        return db.sql("SELECT id FROM review_rule_version WHERE status = 'ACTIVE' LIMIT 1")
                .query(String.class)
                .optional();
    }

    /** 规则版本是否存在且 ACTIVE（M1-8：创建审查须校验规则版本）。 */
    public boolean isActiveRuleVersion(String versionId) {
        Integer count = db.sql("""
                SELECT COUNT(*) FROM review_rule_version WHERE id = :id AND status = 'ACTIVE'
                """)
                .param("id", versionId)
                .query(Integer.class)
                .single();
        return count != null && count > 0;
    }

    /** 按版本查五项规则（seq_no 排序）。 */
    public List<Rule> findRulesByVersion(String versionId) {
        return db.sql("""
                SELECT rule_id, rule_name, check_text, boundary_text, revision_text
                  FROM review_rule
                 WHERE rule_version_id = :versionId
                 ORDER BY seq_no
                """)
                .param("versionId", versionId)
                .query((rs, i) -> new Rule(
                        rs.getString("rule_id"),
                        rs.getString("rule_name"),
                        rs.getString("check_text"),
                        rs.getString("boundary_text"),
                        rs.getString("revision_text")))
                .list();
    }

    private static Long nullableLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }
}
