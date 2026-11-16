package com.contractreview.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 内部网关鉴权集成测试（S1）。
 *
 * <p>验证：无令牌/错令牌返回 401 + 统一错误体；正确令牌放行至业务层；业务 API 与
 * 健康检查不受内部网关过滤器影响。</p>
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class InternalAuthIntegrationTest {

    private static final String TOKEN = "test-internal-token";

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.26")
            .withDatabaseName("contract_review")
            .withCommand("--log-bin-trust-function-creators=1");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> MYSQL.getJdbcUrl()
                + "?useUnicode=true&characterEncoding=utf8&connectionTimeZone=UTC"
                + "&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true&useSSL=false");
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.flyway.baseline-on-migrate", () -> "false");
        registry.add("spring.flyway.baseline-version", () -> "0");
        registry.add("python-service.internal-token", () -> TOKEN);
    }

    @LocalServerPort
    int port;

    private RestTestClient client() {
        return RestTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
    }

    @Test
    void 无令牌访问内部网关返回401统一错误体() {
        client().post().uri("/internal/gateway/run/nonexistent/context")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.code").isEqualTo("UNAUTHORIZED")
                .jsonPath("$.message").isNotEmpty()
                .jsonPath("$.details").isMap();
    }

    @Test
    void 错误令牌访问内部网关返回401() {
        client().post().uri("/internal/gateway/run/nonexistent/context")
                .header(HttpHeaders.AUTHORIZATION, "Bearer wrong-token")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void 正确令牌放行至业务层() {
        // run 不存在 → 业务 404（证明已通过鉴权过滤器，而非 401）
        int status = client().post().uri("/internal/gateway/run/nonexistent/context")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                .exchange()
                .returnResult(String.class)
                .getStatus().value();
        assertThat(status).isEqualTo(404);
    }

    @Test
    void 健康检查无需令牌() {
        client().get().uri("/actuator/health")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("UP");
    }

    @Test
    void 业务API不受内部网关鉴权影响() {
        // 无令牌访问业务 API → 业务 404（NOT_FOUND），而非 401：
        // 证明过滤器只拦 /internal/gateway/*
        client().get().uri("/api/contracts/nonexistent")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.code").isEqualTo("NOT_FOUND");
    }

    @Test
    void 不存在的路由返回404() {
        client().get().uri("/api/contracts")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.code").isEqualTo("NOT_FOUND");
    }

    @Test
    void 导入请求拒绝畸形JSON及同时提供两种输入() {
        for (String body : new String[]{"{", """
                {"filename":"sample.docx","dataBase64":"YWJj","text":"示例正文"}
                """}) {
            client().post().uri("/api/contracts/import")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody()
                    .jsonPath("$.code").isEqualTo("VALIDATION_ERROR");
        }
    }
}
