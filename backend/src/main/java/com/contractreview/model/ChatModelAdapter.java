package com.contractreview.model;

import com.contractreview.common.ConflictException;
import com.contractreview.common.ErrorCode;
import com.contractreview.persistence.ConfigRepository.ModelProfile;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 模型适配器（T2.6）。
 *
 * <p>统一封装 Spring AI 的单次 {@code .call()}（禁用自动重试）；真实模型默认禁用，
 * 启用前须配置凭证、预算、允许清单并冒烟。真实接入（QWEN/DeepSeek）留阶段⑥。</p>
 */
@Component
public class ChatModelAdapter {

    /**
     * 真实模型单次调用。T2.6 仅校验启用态（默认禁用 → MODEL_DISABLED）；
     * 真实 Spring AI 调用在阶段⑥接入（需凭证 + 预算 + 冒烟）。
     */
    public Map<String, Object> call(ModelProfile profile, List<Map<String, Object>> messages,
            List<Map<String, Object>> tools) {
        if (!profile.enabled()) {
            throw new ConflictException(ErrorCode.MODEL_DISABLED, "模型已禁用：" + profile.profileCode());
        }
        // 占位实现：以稳定错误码返回，避免上游把 IllegalStateException 记成 INTERNAL_ERROR
        throw new ConflictException(ErrorCode.MODEL_NOT_IMPLEMENTED,
                "真实模型接入待阶段⑥（需凭证 + 预算 + 冒烟）");
    }
}
