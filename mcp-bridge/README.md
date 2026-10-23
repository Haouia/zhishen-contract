# 智审合同本机 MCP 桥（M1）

桥只通过本机 REST 读取主应用已保存的数据，不直连数据库、不调用模型或网络检索。MCP stdio 消息写入 stdout；诊断信息写入 stderr。

## 构建与启动

Java 21、Maven 3.9+：

```powershell
cd mcp-bridge
mvn package
```

离线协议自检（假凭证、未监听端口；检查 6 个工具发现与断连错误，不访问业务数据）：

```powershell
java -cp "target/test-classes;target/mcp-bridge-1.0.0.jar" cn.zhishen.contracts.bridge.BridgeClientSmoke (Get-Command java).Source (Resolve-Path target/mcp-bridge-1.0.0.jar).Path
```

先在网页 `/mcp-admin.html` 登录、选择只读能力并创建授权。凭证仅显示一次，服务端只保存摘要。主应用需显式设置 `APP_MCP_M1_ENABLED=true` 并重启；默认关闭。

本机 MCP 客户端配置示例（将路径和一次性凭证替换为自己的值）：

```json
{
  "mcpServers": {
    "zhishen": {
      "command": "java",
      "args": ["-jar", "C:\\path\\to\\mcp-bridge-1.0.0.jar"],
      "env": {
        "MCP_BASE_URL": "http://127.0.0.1:8086",
        "MCP_TOKEN": "<一次性凭证>"
      }
    }
  }
}
```

`MCP_TOKEN` 是本项目本机私有凭证，不是 MCP HTTP OAuth。不要写入仓库、日志或截图。仅允许 `http://127.0.0.1` 后端；公网 HTTP MCP 属后续 M4，不在此桥实现。授权撤销会阻止后续读取，不能删除客户端已保存的内容。

六个只读工具：`search_contracts`、`read_contract_version`、`get_review_result`、`list_review_tasks`、`compare_versions`、`read_legal_source`。法规快照表尚未就绪时，最后一项返回 `MCP_LEGAL_UNAVAILABLE`，不会联网获取。需要正文或报告的工具还需在授权时单独开放。业务拒绝返回 MCP `isError=true`；桥断开后端不会返回伪造的成功数据。

当前构建、Inspector 和客户端兼容性验收状态见 `docs/38-MCP接入实施与验收.md` 的实施记录；未实测的客户端不宣称兼容。
