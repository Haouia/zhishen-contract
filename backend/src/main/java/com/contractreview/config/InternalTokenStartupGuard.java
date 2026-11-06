package com.contractreview.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;

/**
 * 内部网关令牌启动守卫（S2）。
 *
 * <p>非 dev/local/test 环境必须显式配置 {@code INTERNAL_TOKEN}，否则拒绝启动——避免把
 * "默认可启动"的便利带到部署环境，使内部网关在没有鉴权的情况下对外可用。</p>
 *
 * <p>dev/local/test 环境允许空令牌（P0 约束：无密钥可启动），但会打印告警；此时
 * {@link InternalTokenFilter} 仍会拒绝所有内部网关请求，需通过 dev-up.sh 导出的默认令牌调用。</p>
 */
@Component
public class InternalTokenStartupGuard implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(InternalTokenStartupGuard.class);

    private final String internalToken;
    private final Environment environment;

    public InternalTokenStartupGuard(@Value("${python-service.internal-token:}") String internalToken,
            Environment environment) {
        this.internalToken = internalToken;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (internalToken != null && !internalToken.isBlank()) {
            return;
        }
        if (isLocalLikeEnvironment()) {
            log.warn("INTERNAL_TOKEN 未配置（dev/local/test 环境）：内部网关将拒绝所有请求。"
                    + "本地演示请使用 scripts/dev-up.sh 或显式导出 INTERNAL_TOKEN。");
            return;
        }
        throw new IllegalStateException(
                "INTERNAL_TOKEN 未配置：非 dev/local/test 环境必须显式设置环境变量 INTERNAL_TOKEN，"
                        + "否则内部网关无法安全启动。修复方式：export INTERNAL_TOKEN=<随机长字符串> 后重启。");
    }

    private boolean isLocalLikeEnvironment() {
        String[] profiles = environment.getActiveProfiles();
        if (profiles.length == 0) {
            profiles = environment.getDefaultProfiles();
        }
        return Arrays.stream(profiles)
                .anyMatch(p -> p.equals("dev") || p.equals("local") || p.equals("test"));
    }
}
