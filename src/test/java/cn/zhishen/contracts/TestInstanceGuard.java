package cn.zhishen.contracts;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * P0 测试入口保护（docs/33 §2.1.3）。
 * 任何 MySQL 测试类的 reset/clear 之前必须调用 {@link #assertSafeTestInstance()}，
 * 防止清理入口访问业务实例 13316 或业务库 zhishen_demo / zhishen_test。
 *
 * 规则（禁止凭端口判定安全）：
 *  - TEST_DB_URL 必须是本机 zhishen_test；
 *  - 端口必须属于专用测试端口 {13317,13318}；
 *  - 必须提供 TEST_SERVER_UUID 与 TEST_DATA_DIR；
 *  - 活实例 @@server_uuid / @@datadir 必须与 TEST_SERVER_UUID / TEST_DATA_DIR 一致；
 *  - TEST_DATA_DIR/auto.cnf 的 server-uuid 必须与 TEST_SERVER_UUID 一致；
 *  - 显式拒绝业务实例身份（uuid 509958e0-… 或数据目录 .runtime-v6\mysql 或端口 13316）。
 */
public final class TestInstanceGuard {
    private TestInstanceGuard() {}

    public static final String BUSINESS_SERVER_UUID = "509958e0-c777-11f1-bf17-00ff8f7e4ddb";
    public static final String BUSINESS_DATA_DIR = "C:\\Users\\legion\\Desktop\\project-01\\.runtime-v6\\mysql";
    public static final int BUSINESS_PORT = 13316;
    public static final int[] ALLOWED_PORTS = {13317, 13318};

    private static final Pattern JDBC = Pattern.compile("^jdbc:mysql://(127\\.0\\.0\\.1|localhost):(\\d+)/zhishen_test(?:\\?.*)?$");

    public record Identity(String host, int port, String database, String serverUuid, String dataDir) {}

    private static String normalizeDir(String dir) {
        return Path.of(dir).toAbsolutePath().normalize().toString().replace('\\', '/').replaceAll("/+$", "").toLowerCase(Locale.ROOT);
    }

    private static String readAutoCnfUuid(String dataDir) {
        try {
            Path file = Path.of(dataDir, "auto.cnf");
            for (String line : Files.readAllLines(file)) {
                if (line.startsWith("server-uuid=")) return line.substring("server-uuid=".length()).trim().toLowerCase(Locale.ROOT);
            }
            throw new IllegalStateException("auto.cnf has no server-uuid at " + dataDir);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("auto.cnf missing or unreadable at " + dataDir, e);
        }
    }

    private static Identity queryIdentity(String host, int port, String user) {
        String password = System.getenv("DB_PASSWORD");
        String url = "jdbc:mysql://" + host + ":" + port + "/?allowPublicKeyRetrieval=true&useSSL=false&connectTimeout=5000";
        try (Connection c = DriverManager.getConnection(url, user, password == null ? "" : password);
             Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT @@server_uuid,@@port,@@datadir")) {
            if (!r.next()) throw new IllegalStateException("No instance identity row");
            return new Identity(host, port, "zhishen_test", r.getString(1).trim().toLowerCase(Locale.ROOT), r.getString(3).trim());
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("Cannot verify test instance identity on " + host + ":" + port, e);
        }
    }

    /** 校验并保护测试实例；通过返回解析后的身份，不通过抛 IllegalStateException。 */
    public static Identity assertSafeTestInstance() {
        String url = System.getenv("TEST_DB_URL");
        if (url == null || url.isBlank()) throw new IllegalStateException("TEST_DB_URL is required for protected test reset");
        Matcher m = JDBC.matcher(url);
        if (!m.matches()) throw new IllegalStateException("TEST_DB_URL must point to local zhishen_test on a dedicated test instance (refusing any other schema)");
        String host = m.group(1);
        int port = Integer.parseInt(m.group(2));
        if (port == BUSINESS_PORT) throw new IllegalStateException("Refusing protected test operation on port 13316 (business instance)");
        boolean allowed = false;
        for (int p : ALLOWED_PORTS) if (p == port) { allowed = true; break; }
        if (!allowed) throw new IllegalStateException("Protected test operation only allowed on dedicated test ports 13317/13318; port " + port + " rejected (ports are not proof of safety)");
        String expectedUuid = System.getenv("TEST_SERVER_UUID");
        String expectedDataDir = System.getenv("TEST_DATA_DIR");
        if (expectedUuid == null || expectedUuid.isBlank() || expectedDataDir == null || expectedDataDir.isBlank())
            throw new IllegalStateException("TEST_SERVER_UUID and TEST_DATA_DIR are required to verify the dedicated test instance identity before any reset");
        expectedUuid = expectedUuid.trim().toLowerCase(Locale.ROOT);
        String user = System.getenv("DB_USER");
        if (user == null || user.isBlank()) throw new IllegalStateException("DB_USER is required to verify test instance identity");
        Identity identity = queryIdentity(host, port, user);
        if (BUSINESS_SERVER_UUID.equals(identity.serverUuid())) throw new IllegalStateException("Refusing protected test operation against the business instance server_uuid");
        if (identity.port() == BUSINESS_PORT || normalizeDir(identity.dataDir()).equals(normalizeDir(BUSINESS_DATA_DIR)))
            throw new IllegalStateException("Refusing protected test operation against the business instance identity (uuid/datadir)");
        if (!expectedUuid.equals(identity.serverUuid())) throw new IllegalStateException("Live server_uuid does not match TEST_SERVER_UUID");
        if (!normalizeDir(expectedDataDir).equals(normalizeDir(identity.dataDir()))) throw new IllegalStateException("Live datadir does not match TEST_DATA_DIR");
        if (!expectedUuid.equals(readAutoCnfUuid(expectedDataDir))) throw new IllegalStateException("TEST_DATA_DIR auto.cnf server-uuid does not match TEST_SERVER_UUID");
        return identity;
    }
}
