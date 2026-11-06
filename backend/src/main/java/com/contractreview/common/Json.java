package com.contractreview.common;

import tools.jackson.databind.json.JsonMapper;

/**
 * 共享 {@link JsonMapper} 单例（线程安全、无状态）。
 *
 * <p>各服务原先各自 {@code JsonMapper.builder().build()}；统一复用本实例。
 * {@code RequestFingerprint} 需要按 key 排序的专用配置，保留自己的 mapper。</p>
 */
public final class Json {

    public static final JsonMapper MAPPER = JsonMapper.builder().build();

    private Json() {}
}
