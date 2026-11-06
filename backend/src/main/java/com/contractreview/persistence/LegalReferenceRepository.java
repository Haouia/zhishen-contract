package com.contractreview.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.LocalDate;
import java.util.List;

/**
 * 法律资料 Repository（JdbcClient 手写 SQL）。
 *
 * <p>负责表：{@code legal_reference}。阶段⑤ T5.2：法律 MCP 补查返回的临时资料以
 * {@code provider=SIMULATED}、{@code verification_status=UNVERIFIED} 落库，仅当次展示，
 * 绝不自动发布（发布流转见阶段⑤ T5.4 资料更新与来源监测）。</p>
 */
@Repository
public class LegalReferenceRepository {

    /** 一条法律资料（补查结果结构化的最小视图）。 */
    public record LegalReference(String refId, String title, String articleNo, String issuer,
            LocalDate issueDate, LocalDate effectiveDate, String effectStatus,
            String effectStatusSource, String content) {}

    private final JdbcClient db;

    public LegalReferenceRepository(JdbcClient db) {
        this.db = db;
    }

    /** 插入一条法律资料（provider=SIMULATED；内容非空则必写 content_sha256）。 */
    public int insert(String id, String provider, String providerRef, String title, String articleNo,
            String issuer, LocalDate issueDate, LocalDate effectiveDate, String effectStatus,
            String effectStatusSource, String sourceUrl, String content, String contentSha256,
            Long externalCallId, String supplementAttemptId) {
        return db.sql("""
                INSERT INTO legal_reference
                    (id, provider, provider_ref, title, article_no, issuer, issue_date, effective_date,
                     effect_status, effect_status_source, source_url, content, content_sha256,
                     retrieved_at, verification_status, external_call_id, supplement_attempt_id)
                VALUES (:id, :provider, :providerRef, :title, :articleNo, :issuer, :issueDate, :effectiveDate,
                        :effectStatus, :effectStatusSource, :sourceUrl, :content, :contentSha256,
                        CURRENT_TIMESTAMP(3), 'UNVERIFIED', :externalCallId, :supplementAttemptId)
                """)
                .param("id", id)
                .param("provider", provider)
                .param("providerRef", providerRef, Types.VARCHAR)
                .param("title", title)
                .param("articleNo", articleNo, Types.VARCHAR)
                .param("issuer", issuer, Types.VARCHAR)
                .param("issueDate", issueDate)
                .param("effectiveDate", effectiveDate)
                .param("effectStatus", effectStatus)
                .param("effectStatusSource", effectStatusSource, Types.VARCHAR)
                .param("sourceUrl", sourceUrl, Types.VARCHAR)
                .param("content", content, Types.VARCHAR)
                .param("contentSha256", contentSha256, Types.VARCHAR)
                .param("externalCallId", externalCallId, Types.BIGINT)
                .param("supplementAttemptId", supplementAttemptId, Types.VARCHAR)
                .update();
    }

    /** 查某次补查（supplement_attempt）落库的全部资料（按 created_at 升序）。 */
    public List<LegalReference> findBySupplementAttempt(String supplementAttemptId) {
        return db.sql("""
                SELECT provider_ref, title, article_no, issuer, issue_date, effective_date,
                       effect_status, effect_status_source, content
                  FROM legal_reference
                 WHERE supplement_attempt_id = :supplementAttemptId
                 ORDER BY created_at
                """)
                .param("supplementAttemptId", supplementAttemptId)
                .query((rs, i) -> new LegalReference(
                        rs.getString("provider_ref"),
                        rs.getString("title"),
                        rs.getString("article_no"),
                        rs.getString("issuer"),
                        rs.getObject("issue_date", LocalDate.class),
                        rs.getObject("effective_date", LocalDate.class),
                        rs.getString("effect_status"),
                        rs.getString("effect_status_source"),
                        rs.getString("content")))
                .list();
    }
}
