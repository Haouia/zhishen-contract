# Python 辅助接口调用（可选）

网站启动、登录、合同管理、审查模拟、审核流转和 MySQL 持久化全部由 Java 完成；没有 Python 服务，也不需要启动 Python 才能访问网站。

此目录是标准库 CLI 客户端，仅经 HTTP 调用 Java API，不连接数据库，不生成审查结论。

```powershell
# 从 V6 项目根目录运行；不设置密码时会安全交互输入
python python-assistant/java_api_client.py summary
# 显式执行下面命令才会新建一份虚构合同
python python-assistant/java_api_client.py create-sample --sample A
```

可选环境变量：`JAVA_BASE_URL`（默认本机 8086）、`JAVA_USERNAME`（默认 demo）、`JAVA_PASSWORD`（也可不设置，交互输入）。不要将密码放在命令行参数或提交进版本库。

客户端管理 Cookie 和 CSRF，使用 15 秒超时，退出时注销。仅接受 localhost/127.0.0.1 的 HTTP 地址，拒绝重定向，避免凭据被转发到其他站点。输出只包含统计数量或新合同编号。

后续若需要 Python 调用外部 AI 或解析文件：新增独立适配层，并由 Java 控制任务、权限、超时和结果校验；模型凭据仅放服务端。目前未实现外部 AI 调用。
