package com.contractreview.gateway;

import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 请求指纹（SHA-256）。
 *
 * <p>机制（EXR-004 / 需求 §5.3）：{@code (run_id, step_no)} 唯一键 + 请求指纹；
 * 同键同指纹可复用已存响应，同键异指纹必须 409 拒绝不覆盖。</p>
 *
 * <p>规范化规则：字段按字母序排序后序列化（JSON），保证同一请求的等价表示
 * 得到同一指纹（与 Python 侧 {@code canonical()} 的稳定序列化约定对齐）。</p>
 */
@Component
public class RequestFingerprint {

    /** 字段按 key 排序，保证规范化结果确定（与字段插入顺序无关）。 */
    private final JsonMapper mapper = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();

    /** 计算规范化请求文本的 SHA-256（小写 hex，64 字符）。 */
    public String sha256Hex(String canonicalForm) {
        return sha256Hex(canonicalForm.getBytes(StandardCharsets.UTF_8));
    }

    /** 计算字节序列的 SHA-256（小写 hex，64 字符）。 */
    public String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 为 JDK 强制算法，实际不会触发
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 规范化序列化（字段字母序），供 claim 比对与指纹计算。 */
    public String canonicalize(Object request) {
        try {
            return mapper.writeValueAsString(request);
        } catch (JacksonException e) {
            throw new IllegalStateException("请求规范化失败", e);
        }
    }

    /** 计算请求的规范化指纹（canonicalize 后 SHA-256）。 */
    public String fingerprint(Object request) {
        return sha256Hex(canonicalize(request));
    }
}
