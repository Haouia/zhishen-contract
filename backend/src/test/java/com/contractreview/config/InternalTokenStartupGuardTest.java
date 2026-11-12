package com.contractreview.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 启动守卫测试（A2）：非本地环境缺令牌必须在启动阶段失败，本地环境放行并告警。
 */
class InternalTokenStartupGuardTest {

    private static Environment profiles(String... active) {
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(active);
        when(environment.getDefaultProfiles()).thenReturn(new String[]{"prod"});
        return environment;
    }

    @Test
    void 生产环境缺少令牌拒绝启动() {
        InternalTokenStartupGuard guard = new InternalTokenStartupGuard("", profiles("prod"));

        assertThatThrownBy(guard::start)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("INTERNAL_TOKEN");
        assertThat(guard.isRunning()).isFalse();
    }

    @Test
    void 生产环境配置令牌后正常启动() {
        InternalTokenStartupGuard guard = new InternalTokenStartupGuard("secret", profiles("prod"));

        guard.start();

        assertThat(guard.isRunning()).isTrue();
        assertThat(guard.getPhase()).isLessThan(Integer.MAX_VALUE);
    }

    @Test
    void dev环境空令牌放行并告警() {
        InternalTokenStartupGuard guard = new InternalTokenStartupGuard("", profiles("dev"));

        guard.start();

        assertThat(guard.isRunning()).isTrue();
    }
}
