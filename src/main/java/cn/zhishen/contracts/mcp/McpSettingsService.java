package cn.zhishen.contracts.mcp;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import cn.zhishen.contracts.ApiException;
import cn.zhishen.contracts.Db;

/** M1/M2/M3 独立开关（docs/33 §3）：配置默认关闭；启动时同步到 mcp_settings 行。 */
@Service
public class McpSettingsService {
    private final Db db;
    private final boolean m1Enabled, m2Enabled, m3Enabled;
    private final String bridgeVersion;
    public McpSettingsService(Db db,
                              @Value("${app.mcp.m1-enabled:false}") boolean m1,
                              @Value("${app.mcp.m2-enabled:false}") boolean m2,
                              @Value("${app.mcp.m3-enabled:false}") boolean m3,
                              @Value("${app.mcp.bridge-version:}") String version) {
        this.db = db;
        this.m1Enabled = m1;
        this.m2Enabled = m2;
        this.m3Enabled = m3;
        this.bridgeVersion = version;
    }
    @PostConstruct
    void sync() {
        db.update("INSERT INTO mcp_settings(id,m1_enabled,m2_enabled,m3_enabled,bridge_version,updated_at) VALUES(1,?,?,?,?,?) "
                + "ON DUPLICATE KEY UPDATE m1_enabled=VALUES(m1_enabled),m2_enabled=VALUES(m2_enabled),m3_enabled=VALUES(m3_enabled),bridge_version=VALUES(bridge_version),updated_at=VALUES(updated_at)",
                m1Enabled ? 1 : 0, m2Enabled ? 1 : 0, m3Enabled ? 1 : 0, bridgeVersion, Db.now());
    }
    public void requireM1() {
        if (!m1Enabled) throw new ApiException(403, "MCP_DISABLED", "MCP 接入功能未启用");
    }
    public void requireM2() {
        if (!m2Enabled) throw new ApiException(403, "MCP_DISABLED", "MCP 参考资料检索未启用");
    }
    public void requireM3() {
        if (!m3Enabled) throw new ApiException(403, "MCP_DISABLED", "MCP 写入提案未启用");
    }
    public boolean m1() { return m1Enabled; }
    public boolean m2() { return m2Enabled; }
    public boolean m3() { return m3Enabled; }
}
