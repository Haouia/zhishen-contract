# 智审合同 · Java 后端镜像（多阶段构建）
# 构建：docker build -t contract-review-backend ./backend
# 说明：运行层用 JRE + 非 root 用户；Linux 使用系统 cacerts（无需 Windows-ROOT 参数）。

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build

# 先只拷 pom，利用层缓存跳过重复依赖下载
COPY pom.xml ./
# 阿里云 Maven 镜像（国内加速；海外构建可删除本行）
RUN mkdir -p /root/.m2 && echo '<settings><mirrors><mirror><id>aliyunmaven</id><mirrorOf>central</mirrorOf><url>https://maven.aliyun.com/repository/public</url></mirror></mirrors></settings>' > /root/.m2/settings.xml
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -q package -DskipTests


FROM eclipse-temurin:21-jre-jammy AS runtime

RUN sed -i 's|archive.ubuntu.com|mirrors.aliyun.com|g; s|security.ubuntu.com|mirrors.aliyun.com|g; s|ports.ubuntu.com|mirrors.aliyun.com|g' /etc/apt/sources.list 2>/dev/null || true; \
    sed -i 's|archive.ubuntu.com|mirrors.aliyun.com|g; s|security.ubuntu.com|mirrors.aliyun.com|g' /etc/apt/sources.list.d/*.sources 2>/dev/null || true; \
    apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && useradd --uid 10001 --create-home --shell /usr/sbin/nologin appuser

WORKDIR /app
COPY --from=build /build/target/contract-review-backend-0.1.0.jar /app/app.jar

# 日志目录（compose 挂卷）；SQL 迁移由 bind-mount 提供到 /app/migrations
RUN mkdir -p /app/logs && chown -R appuser:appuser /app
USER appuser

EXPOSE 8080

# 2核4G 默认；4核8G 可通过 compose 覆盖 JAVA_TOOL_OPTIONS
ENV JAVA_TOOL_OPTIONS="-Xms256m -Xmx768m -XX:MaxMetaspaceSize=256m"

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
