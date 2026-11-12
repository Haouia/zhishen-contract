# 依赖版本锁定（dependency-lock）

整理日期：2026年11月04日。记录阶段② T2.1「最小 pom 验证 Spring Boot 4.1 系列 + Spring AI 2.0.2 在 Java 21 下编译运行」的结论与精确版本。验证方式：`mvn -DskipTests compile` 与 `mvn test-compile` 均以退出码 0 通过，`ContractReviewApplication.class` 已产出。

## 1. 基线硬约束（与计划文档一致，未改动）

| 项 | 值 | 说明 |
|---|---|---|
| JDK | 21 | `java.version=21` |
| Spring Boot | 4.1.2 | `spring-boot-starter-parent` 4.1.2 |
| Spring AI | 2.0.2 | `spring-ai-bom` 导入，MCP 入口为 `spring-ai-starter-mcp-client` |
| 构建 | Maven | `backend/pom.xml`，JdbcClient 手写 SQL（不用 JPA） |

## 2. 精确解析版本（`mvn dependency:tree` 实测）

| Group:Artifact | 版本 | 作用域 | 用途 |
|---|---|---|---|
| org.springframework.boot:spring-boot-starter-web | 4.1.2 | compile | REST 接口 |
| org.springframework.boot:spring-boot-starter-validation | 4.1.2 | compile | 参数校验 |
| org.springframework.boot:spring-boot-starter-actuator | 4.1.2 | compile | 健康/监控 |
| org.springframework.boot:spring-boot-starter-jdbc | 4.1.2 | compile | JdbcClient 手写 SQL |
| com.mysql:mysql-connector-j | 9.7.0 | runtime | MySQL 驱动 |
| org.springframework.boot:spring-boot-starter-flyway | 4.1.2 | compile | Flyway 自动配置入口（Spring Boot 4.x 必需） |
| org.springframework.boot:spring-boot-flyway | 4.1.2 | compile | Flyway 自动配置模块（传递依赖） |
| org.flywaydb:flyway-core | 12.4.0 | compile | Flyway 核心（传递依赖） |
| org.flywaydb:flyway-mysql | 12.4.0 | compile | MySQL 方言（独立模块） |
| org.springframework.boot:spring-boot-starter-data-redis | 4.1.2 | compile | Redis（阶段③启用） |
| org.springframework.ai:spring-ai-starter-mcp-client | 2.0.2 | compile | MCP Client（阶段⑤启用） |
| org.springframework.boot:spring-boot-starter-test | 4.1.2 | test | 测试 |
| org.testcontainers:testcontainers | 2.0.5 | test | 容器核心 |
| org.testcontainers:testcontainers-junit-jupiter | 2.0.5 | test | JUnit 集成 |
| org.testcontainers:testcontainers-mysql | 2.0.5 | test | MySQL 容器 |
| org.testcontainers:testcontainers-jdbc | 2.0.5 | test | 传递依赖 |
| org.testcontainers:testcontainers-database-commons | 2.0.5 | test | 传递依赖 |

## 3. 关键踩坑一：Spring Boot 4.x 把 Flyway 自动配置拆到 starter-flyway

Spring Boot 4.0 起，`FlywayAutoConfiguration` 从 `spring-boot-autoconfigure` 拆出，移入独立的 `spring-boot-flyway` 模块。**仅依赖 `flyway-core` + `flyway-mysql` 不再触发 Flyway 自动配置**。

- 现象：应用能正常启动、health 返回 UP，但 Flyway **完全静默** —— 不输出日志、不创建 `flyway_schema_history` 表、`filesystem:` 迁移目录被忽略（datasource 甚至懒加载到首个请求才初始化）。
- 修复：用 `org.springframework.boot:spring-boot-starter-flyway` 替换直接依赖的 `flyway-core`（starter 传递引入 `spring-boot-flyway` 自动配置 + `flyway-core`）；`flyway-mysql` 仍需保留（MySQL 方言自 Flyway 8.2+ 为独立模块）。
- 验证：引入后 Flyway 正常执行 —— `Successfully validated 3 migrations` → `Creating Schema History table ... with baseline` → `Successfully baselined schema with version: 3` → `Schema ... up to date. No migration necessary.`

## 4. 关键踩坑二：Testcontainers 2.x 模块重命名

Testcontainers 2.0 起（1.x → 2.x）对模块做了**前缀统一重命名**，旧坐标已无 2.0.x 版本，必须改用新名：

| 旧坐标（1.x，已废弃） | 新坐标（2.x，本仓库使用） |
|---|---|
| org.testcontainers:junit-jupiter | org.testcontainers:**testcontainers-junit-jupiter** |
| org.testcontainers:mysql | org.testcontainers:**testcontainers-mysql** |

- 现象：若沿用 1.x 旧名，`mvn compile` 报 `'dependencies.dependency.version' for org.testcontainers:junit-jupiter:jar is missing`（因 BOM 2.0.5 只管理新名，旧名无版本）。
- `testcontainers-bom:2.0.5` 只管理重命名后的新坐标，故 BOM 版本**无需回退 1.x**，只需把 artifactId 换成新名即可。

## 5. 其他锁定说明

- **Spring AI 的 MCP starter 正确名**：`spring-ai-starter-mcp-client`（`spring-ai-mcp-client-spring-boot-starter` 仅存在于 1.0.0-M6，2.x 已废弃）。计划文档所记正确。
- **Spring Boot 4.1 不再管理 Testcontainers 版本**：故 pom 显式 `dependencyManagement` 导入 `testcontainers-bom`（否则 spring-boot-starter-test 内的 testcontainers 传递版本可能漂移）。
- **Flyway 走 `filesystem:../SQL/migrations`**：SQL 目录为唯一权威源，`application.yml` 已配 `baseline-on-migrate=true` + `baseline-version=3`（阶段①脚本已手动执行 V1~V3，无 flyway 历史表）。
- **Spring Boot 4.x 移除 `RestClient.Builder` 自动配置**：Spring Boot 4.1 的 autoconfigure 不再提供 `RestClient.Builder` bean（`NoSuchBeanDefinitionException`）。`PythonClient` 改用 `RestClient.builder().baseUrl(...).build()` 静态工厂手动构建，不注入 Builder。
- **Testcontainers MySQL 建触发器需 `log_bin_trust_function_creators=1`**：MySQL 8 容器默认开启 binlog 且 `test` 用户无 `SUPER` 权限，Flyway 从头执行 V1（含 `CREATE TRIGGER`）会报 `You do not have the SUPER privilege and binary logging is enabled`。集成测试容器须 `.withCommand("--log-bin-trust-function-creators=1")`（仅测试环境；本机 docker-compose 的 MySQL 用 root 且已关闭 binlog，不受影响）。
- **Flyway 可从头执行 V1~V3（含 DELIMITER 触发器）**：Flyway 12.4 的 MySQL parser 能正确处理 V1 里的 `DELIMITER $$ ... DELIMITER ;` 触发器块与 V3 的 `CREATE OR REPLACE VIEW`。集成测试覆盖 `spring.flyway.baseline-on-migrate=false` + `baseline-version=0` 即可在全新空库上完整重建 40 表 + 10 触发器 + 7 视图。

## 6. 验证命令（可复现）与结果

```bash
cd backend
mvn -q -DskipTests compile      # 主代码编译，退出码 0
mvn -q test                     # 单元 + 集成测试（Testcontainers MySQL），退出码 0
mvn dependency:tree             # 核对上表版本
mvn spring-boot:run             # 冒烟运行（需 MySQL 3307 / Redis 6379 在线；本机需 SPRING_PROFILES_ACTIVE=dev，默认 profile 为 prod）
```

冒烟运行实测（2026年11月04日）：

- `http://127.0.0.1:8080/actuator/health` → `{"groups":["liveness","readiness"],"status":"UP"}`
- Flyway 基线成功：`flyway_schema_history` 表创建，含 1 条 `<< Flyway Baseline >>` 记录（version 3，success=1）
- `Started ContractReviewApplication in 5.189 seconds`，Tomcat/11.0.27 on 8080
- 两条无害 WARN 来自 Spring AI MCP（`SyncMcpSamplingProvider` / `SyncMcpElicitationProvider`：无 sampling/elicitation 方法），阶段⑤接入真实 MCP 前属预期

