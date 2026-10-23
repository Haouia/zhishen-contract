# P2：本机 HTTPS 代理验收

> 2026-10-20。本机 Caddy + TLS + V13 JAR + 隔离 MySQL + Edge 的实际验收；无公开监听、证书安装、后台服务安装或公网发布。实际域名、正式证书和目标环境仍须独立验收。

## 证据

[https-proxy-result.json](../verification/p4-recovery/https-proxy-result.json) 记录 6 项通过，绑定 JAR、Caddy 二进制和 `ops/Caddyfile` 的 SHA-256。JAR 与文档 22 的恢复候选相同（`8f57c5b7…`）；没有修改应用以绕过已有网络门禁。

1. 真实 Caddy 配置校验成功，监听固定为 `127.0.0.1`。
2. Node 显式信任本次 localhost 自签证书，完成实际 TLS 校验和登录；响应 Cookie 为 Secure / HttpOnly / SameSite=Strict，HSTS、CSP、禁止缓存头符合预期。
3. 错误 Host 返回 421；缺少/跨站 Origin 与缺少 CSRF 的写操作拒绝。
4. 客户端伪造的 Forwarded/X-Forwarded-* 被代理清除/覆盖；直接访问后端、没有完整代理上下文时返回 `PROXY_REJECTED`。
5. 普通 JSON 建档成功；既有协议明确拒绝分块传输，64 KiB JSON 上限和 3 MiB 代理总上限均返回 413。
6. 实际 Edge 经 HTTPS 登录、DOCX 预览/保存/原件下载通过，原件字节一致；退出后旧会话 401，无页面脚本异常。

Edge 仅在该测试浏览器上下文忽略自签证书错误；没有安装信任根或关闭系统验证。Node 请求使用显式 CA 验证，不设置 `rejectUnauthorized=false`。测试证书有效期一天，私钥在受限 `.runtime/` 目录生成并于测试结束删除。

## 代理配置

`ops/Caddyfile` 使用以下显式环境变量：

| 变量 | 本机演练含义 |
| --- | --- |
| PILOT_TLS_PORT | 本次分配的 TLS 端口 |
| PILOT_HOST | `localhost:端口`；必须与应用 `APP_PUBLIC_ORIGIN` 的 authority 完全一致 |
| PILOT_BACKEND_PORT | 同机仅回环监听的候选端口 |
| PILOT_TLS_CERT / PILOT_TLS_KEY | 本次证书及受限私钥的绝对路径 |

应用同时设置 `APP_PILOT_ENABLED=true`、`SESSION_SECURE=true`、`APP_PUBLIC_ORIGIN=https://localhost:端口`，其余试点范围沿用文档 17。代理停用管理 API、配置持久化和自动证书获取；只接收固定 Host，覆盖后端 Host/X-Forwarded-Host/Proto，移除 Forwarded，限制 3 MiB 并配置请求缓冲及超时。配置方式依据 Caddy 的[反向代理](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy)、[请求体限额](https://caddyserver.com/docs/caddyfile/directives/request_body)和[TLS 指令](https://caddyserver.com/docs/caddyfile/directives/tls)官方文档。

本轮工具来自 [Caddy v2.11.7 官方发布](https://github.com/caddyserver/caddy/releases/tag/v2.11.7)。[caddy-tool.json](../verification/p4-recovery/caddy-tool.json) 记录官方下载 URL、发布资产摘要和本地二进制摘要；下载 ZIP 与官方 API 资产 SHA-256 一致。许可原文保留在 `verification/p4-recovery/tool-notices/caddy/LICENSE`。这证明本轮来源和内容一致性，尚未完成生产工具全依赖安全/许可证验收；工具不会进入应用 JAR 或源码交付包。

## 复跑

显式配置 `RUN_HTTPS_TESTS=true`、仅指向 `:13316/zhishen_test` 的 `TEST_DB_URL`、测试库凭据、`APP_JAR`、`CADDY_BIN`、`MYSQL_BIN`、PowerShell 7 的 `POWERSHELL_BIN`、`PLAYWRIGHT_MODULE`，然后运行：

```powershell
node tests/https-proxy.cjs
```

脚本清空该隔离测试库、生成受限证书、启动自己的 JVM/Caddy/Edge，再终止本次进程、删除测试私钥并清理测试数据。不能与其他重置该测试库的测试并行。不存在自动下载/升级代理、信任证书或公开部署步骤。

## 正式环境仍需验收

- 本配置保持回环绑定，不能直接提供公网入口。正式入口的防火墙、网络拓扑、证书链/续期、批准域名、TLS 策略和代理主机身份须按最终环境实施并复测。
- 后端以同机回环及覆盖后的头识别代理。同机不受信任进程可能伪造这些头；生产主机必须限制登录和执行权限。若代理与应用分机或存在不可信同机工作负载，必须先重新设计连接认证边界。
- 请求缓冲不改变应用拒绝分块请求的协议。商业客户端需使用已验收浏览器/固定长度上传；如需其他客户端，先补协议及上传限额测试。
- 正式账号首次凭据交付、密钥轮换、访问日志留存/脱敏、外部监控与事故接收人尚待验收。本机的虚构账号及自签证书不能用于交付。
