package com.contractreview.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * 内部网关鉴权注册（S1）。
 *
 * <p>把 {@link InternalTokenFilter} 限定到 {@code /internal/gateway/*}：业务 REST API
 * （{@code /api/*}）、健康检查（{@code /actuator/health}）不经过该过滤器，保持本机开发
 * 与演示时的零鉴权可用性。</p>
 */
@Configuration
public class InternalAuthConfig {

    @Bean
    public FilterRegistrationBean<InternalTokenFilter> internalTokenFilter(
            @Value("${python-service.internal-token:}") String internalToken) {
        FilterRegistrationBean<InternalTokenFilter> registration =
                new FilterRegistrationBean<>(new InternalTokenFilter(internalToken));
        registration.addUrlPatterns("/internal/gateway/*");
        registration.setName("internalTokenFilter");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }
}
