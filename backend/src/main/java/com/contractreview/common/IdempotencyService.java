package com.contractreview.common;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/**
 * 通用幂等服务（操作 {@code idempotency_record}，单表、直接 JdbcClient，不经过 Repository 层）。
 *
 * <p>语义（需求 IR-008、FR-MOD-006）：{@code (scope, idempotency_key)} 唯一；
 * 同一键但请求摘要不同必须返回冲突，不得复用旧资源。</p>
 *
 * <p>{@code scope} 取值须匹配 {@code idempotency_record.scope} 的 ENUM（以 SQL 为准）：
 * {@code CREATE_REVIEW}/{@code CREATE_QUESTION}/{@code SUBMIT_REVIEW_DECISION} 等。</p>
 */
@Service
public class IdempotencyService {

    private final JdbcClient jdbcClient;

    public IdempotencyService(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /** 幂等领取结果：是否已存在、资源指针、已存请求摘要、记录状态。 */
    public record Claim(boolean existed, String resourceId, String requestDigest, String state) {}

    private record Row(String requestSha256, String resourceId, String state) {}

    private static final RowMapper<Row> ROW_MAPPER = (rs, i) -> new Row(
            rs.getString("request_sha256"),
            rs.getString("resource_id"),
            rs.getString("state"));

    /**
     * 按 (scope, key) 领取幂等资源。
     *
     * @param scope         幂等作用域（如 {@code CREATE_REVIEW}）
     * @param key           幂等键（调用方生成）
     * @param requestDigest 请求摘要 SHA-256（异摘要须冲突）
     * @param resourceType  资源类型（如 {@code agent_run}）
     * @param resourceId    资源指针（如 runId）
     * @return 已存在则返回旧资源指针，否则创建并返回
     * @throws ConflictException 同键异摘要
     */
    public Claim claimOrCreate(String scope, String key, String requestDigest,
            String resourceType, String resourceId) {
        Optional<Row> existing = select(scope, key);
        if (existing.isPresent()) {
            return reuseOrReclaim(existing.get(), scope, key, requestDigest, resourceId);
        }

        try {
            jdbcClient.sql("""
                    INSERT INTO idempotency_record
                        (id, scope, idempotency_key, request_sha256, state, resource_type, resource_id)
                    VALUES (:id, :scope, :key, :digest, 'IN_PROGRESS', :resourceType, :resourceId)
                    """)
                    .param("id", UUID.randomUUID().toString())
                    .param("scope", scope)
                    .param("key", key)
                    .param("digest", requestDigest)
                    .param("resourceType", resourceType)
                    .param("resourceId", resourceId)
                    .update();
        } catch (DuplicateKeyException e) {
            // 并发竞争：唯一键 uk_ir_scope_key 兜底，重新读取并比对
            Optional<Row> raced = select(scope, key);
            if (raced.isPresent()) {
                return reuseOrReclaim(raced.get(), scope, key, requestDigest, resourceId);
            }
            throw e; // 理论不可达
        }
        return new Claim(false, resourceId, requestDigest, "IN_PROGRESS");
    }

    /**
     * 已存在记录的处理：摘要必须一致；{@code FAILED} 记录允许同摘要重新领取。
     *
     * <p>重新领取会把 state 重置为 IN_PROGRESS 并写入新的资源指针——若不允许重试，
     * 一次业务落库失败会让同一内容永久卡死在“幂等记录指向的资源不存在”。</p>
     */
    private Claim reuseOrReclaim(Row row, String scope, String key, String requestDigest,
            String resourceId) {
        requireSameDigest(row, requestDigest, scope, key);
        if ("FAILED".equals(row.state())) {
            jdbcClient.sql("""
                    UPDATE idempotency_record
                       SET state = 'IN_PROGRESS', resource_id = :resourceId
                     WHERE scope = :scope AND idempotency_key = :key AND state = 'FAILED'
                    """)
                    .param("resourceId", resourceId)
                    .param("scope", scope)
                    .param("key", key)
                    .update();
            return new Claim(false, resourceId, requestDigest, "IN_PROGRESS");
        }
        return new Claim(true, row.resourceId(), row.requestSha256(), row.state());
    }

    private Optional<Row> select(String scope, String key) {
        return jdbcClient.sql("""
                SELECT request_sha256, resource_id, state
                  FROM idempotency_record
                 WHERE scope = :scope AND idempotency_key = :key
                """)
                .param("scope", scope)
                .param("key", key)
                .query(ROW_MAPPER)
                .optional();
    }

    private void requireSameDigest(Row row, String requestDigest, String scope, String key) {
        if (!row.requestSha256().equals(requestDigest)) {
            throw new ConflictException(ErrorCode.CONFLICT,
                    "幂等键已存在但请求摘要不一致：" + scope + "/" + key);
        }
    }

    /**
     * 标记幂等记录 FAILED（业务落库异常、事务回滚后调用）。
     *
     * <p>只有 FAILED 记录允许被 {@link #claimOrCreate} 同摘要重新领取；IN_PROGRESS 记录
     * 保持“正在处理”语义，COMPLETED 记录保持幂等复用语义。</p>
     */
    public int markFailed(String scope, String key) {
        return jdbcClient.sql("""
                UPDATE idempotency_record
                   SET state = 'FAILED'
                 WHERE scope = :scope AND idempotency_key = :key AND state = 'IN_PROGRESS'
                """)
                .param("scope", scope)
                .param("key", key)
                .update();
    }

    /** 标记幂等记录 COMPLETED（业务落库成功后、同事务调用）。 */
    public int complete(String scope, String key, String resourceId) {
        return jdbcClient.sql("""
                UPDATE idempotency_record
                   SET state = 'COMPLETED', resource_id = :resourceId
                 WHERE scope = :scope AND idempotency_key = :key AND state = 'IN_PROGRESS'
                """)
                .param("scope", scope)
                .param("key", key)
                .param("resourceId", resourceId)
                .update();
    }
}
