<#
.SYNOPSIS
P0 统一日常启动入口（docs/33 §2.1.4；实施记录 docs/34 §4）。
取代 .runtime 下的多个临时预览脚本（terra-ui-preview.ps1 等）。

.PARAMETER Mode
  Demo            业务演示：校验业务实例身份（project-01\.runtime-v6\mysql @13316，
                  server_uuid 509958e0-c777-11f1-bf17-00ff8f7e4ddb），dot-source
                  .runtime/local-env.ps1 后启动网站。模型外发保持关闭（默认安全）。
  Test            独立测试：启动专用测试实例（仓库内 .runtime/mysql @13317/13318），
                  校验实例身份后初始化测试库与测试账号，并导出
                  TEST_DB_URL / TEST_SERVER_UUID / TEST_DATA_DIR / DB_USER / DB_PASSWORD
                  供测试清理 guard（tests/test-instance-guard.js、
                  TestInstanceGuard.java、scripts/protect-business-instance.ps1）使用。
                  配合 -Stop 停止该测试实例（停止前同样校验身份）。
  ApprovedNetwork 获准联网：Demo 基础上显式开启模型联网开关（需本机已配置
                  DEEPSEEK_API_KEY）。仅开启开关，不发起任何调用；
                  打印 30 元 / 最多 50 次预算红线提示。

.PARAMETER Build  透传给 scripts/start.ps1 的 -Build（缺 JAR 时自动 mvn package）。
.PARAMETER Stop   仅 Test 模式：停止专用测试实例。
.PARAMETER TestPort Test 模式端口，默认 13317（候选 13317/13318）。
.PARAMETER MysqlHome MySQL 8.0 安装目录。

红线：本脚本绝不初始化数据目录（无 auto.cnf 即拒绝）、绝不清理/重置业务库
（13316 / zhishen_demo / zhishen_test），绝不打印任何密码。
#>
param(
    [Parameter(Position=0)][ValidateSet('Demo','Test','ApprovedNetwork')][string]$Mode = 'Demo',
    [switch]$Stop,
    [switch]$Build,
    [ValidateSet(13317,13318)][int]$TestPort = 13317,
    [string]$MysqlHome = 'C:\Program Files\MySQL\MySQL Server 8.0'
)
$ErrorActionPreference = 'Stop'
Set-ExecutionPolicy -Scope Process Bypass -Force -ErrorAction SilentlyContinue
$root = Split-Path $PSScriptRoot -Parent
Set-Location -LiteralPath $root
. (Join-Path $PSScriptRoot 'protect-business-instance.ps1')

# ---- 钉死的实例身份（与 docs/34 §1、§3 一致） ----
$BusinessServerUuid = '509958e0-c777-11f1-bf17-00ff8f7e4ddb'
$BusinessDataDir    = 'C:\Users\legion\Desktop\project-01\.runtime-v6\mysql'
$BusinessPort       = 13316
$TestDataDir        = Join-Path $root '.runtime\mysql'   # 仓库内旧空实例，专用测试数据目录
$MySqlBin           = Join-Path $MysqlHome 'bin\mysql.exe'
$MySqlAdmin         = Join-Path $MysqlHome 'bin\mysqladmin.exe'
$MySqlD             = Join-Path $MysqlHome 'bin\mysqld.exe'
if (-not (Test-Path -LiteralPath $MySqlD)) { throw "mysqld not found in $MysqlHome" }

function Wait-MySqlPort([int]$Port, [int]$ProcessId, [int]$TimeoutSeconds = 60) {
    for ($i = 0; $i -lt ($TimeoutSeconds * 2); $i++) {
        $listener = Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue
        if ($listener -and ($ProcessId -eq 0 -or $listener.OwningProcess -eq $ProcessId)) { return }
        if ($ProcessId -ne 0) {
            $p = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
            if (-not $p) { throw "mysqld process $ProcessId exited before listening on port $Port" }
        }
        Start-Sleep -Milliseconds 500
    }
    throw "mysqld did not listen on port $Port within ${TimeoutSeconds}s"
}

<#
.SYNOPSIS 启动已初始化数据目录上的隔离 mysqld（不初始化、不删除任何数据）。
若端口已有监听则交由调用方做身份校验。
#>
function Start-MySqlInstance([string]$DataDir, [int]$Port, [string]$LogPrefix) {
    if (-not (Test-Path -LiteralPath (Join-Path $DataDir 'auto.cnf'))) {
        throw "Data directory $DataDir has no auto.cnf. This script never initializes data directories."
    }
    if (Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue) { return }
    $outLog = Join-Path $root ('.runtime\' + $LogPrefix + '.out.log')
    $errLog = Join-Path $root ('.runtime\' + $LogPrefix + '.err.log')
    $process = Start-Process -FilePath $MySqlD -ArgumentList @('--no-defaults', ('--basedir="' + $MysqlHome + '"'), ('--datadir="' + $DataDir + '"'), '--bind-address=127.0.0.1', ('--port=' + $Port), '--mysqlx=0', '--tls-version=TLSv1.2,TLSv1.3', '--skip-log-bin', '--console') -WindowStyle Hidden -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru
    Wait-MySqlPort -Port $Port -ProcessId $process.Id
}

<#
.SYNOPSIS 校验业务实例身份并确保在线（Demo / ApprovedNetwork 共用）。
身份不符（uuid/数据目录/端口任一不匹配）即拒绝，防止误连其他实例。
#>
function Assert-BusinessInstanceOnline {
    if (-not (Test-Path -LiteralPath (Join-Path $root '.runtime\local-env.ps1'))) {
        throw 'Missing .runtime/local-env.ps1 (private local config).'
    }
    . (Join-Path $root '.runtime\local-env.ps1')
    Start-MySqlInstance -DataDir $BusinessDataDir -Port $BusinessPort -LogPrefix 'p0-demo-mysql'
    $identity = Get-MySqlInstanceIdentity -Host '127.0.0.1' -Port $BusinessPort -User $env:DB_USER -Password $env:DB_PASSWORD -MySqlBin $MySqlBin
    if ($identity.ServerUuid.Trim().ToLowerInvariant() -ne $BusinessServerUuid) {
        throw "BUSINESS_IDENTITY_MISMATCH: port $BusinessPort serves server_uuid $($identity.ServerUuid); expected the business instance $BusinessServerUuid. Refusing to run the demo against a different instance."
    }
    if ((Resolve-ComparablePath $identity.DataDir) -ne (Resolve-ComparablePath $BusinessDataDir)) {
        throw "BUSINESS_DATADIR_MISMATCH: live datadir $($identity.DataDir) is not the business data directory. Refusing to connect."
    }
    Write-Host ("[run] 业务实例身份已核对：uuid=$($identity.ServerUuid) port=$($identity.Port) datadir=$($identity.DataDir)")
}

<#
.SYNOPSIS 读取测试实例 root 凭据候选（仅用于连接，绝不打印）。
#>
function Get-TestRootPasswords {
    $candidates = @()
    $passwordFile = Join-Path $root '.runtime\root-password.txt'
    if (Test-Path -LiteralPath $passwordFile) {
        $value = (Get-Content -LiteralPath $passwordFile -Raw).Trim()
        if ($value) { $candidates += $value }
    }
    $initFile = Join-Path $root '.runtime\mysql-init.sql'
    if (Test-Path -LiteralPath $initFile) {
        $match = [regex]::Match((Get-Content -LiteralPath $initFile -Raw), "ALTER USER 'root'@'localhost' IDENTIFIED BY '([^']+)'")
        if ($match.Success) { $candidates += $match.Groups[1].Value }
    }
    return $candidates | Select-Object -Unique
}

<#
.SYNOPSIS 用 root 凭据候选读取测试实例身份；全部失败返回 $null。
#>
function Get-TestInstanceIdentity {
    foreach ($candidate in (Get-TestRootPasswords)) {
        try {
            return Get-MySqlInstanceIdentity -Host '127.0.0.1' -Port $TestPort -User 'root' -Password $candidate -MySqlBin $MySqlBin
        }
        catch { }
    }
    return $null
}

<#
.SYNOPSIS Test 模式：启动/复用/停止专用测试实例并导出测试环境变量。
#>
function Invoke-TestMode {
    if (-not (Test-Path -LiteralPath (Join-Path $TestDataDir 'auto.cnf'))) {
        throw "Test data directory $TestDataDir has no auto.cnf. This script never initializes data directories; keep the dedicated test instance directory intact."
    }
    if ($Stop) {
        $listener = Get-NetTCPConnection -State Listen -LocalPort $TestPort -ErrorAction SilentlyContinue
        if (-not $listener) { Write-Host '[run] 专用测试实例未在运行。'; return }
        $identity = Get-TestInstanceIdentity
        if (-not $identity) { throw 'TEST_IDENTITY_UNVERIFIABLE: cannot verify the running instance on the test port; refusing to stop an unverified instance.' }
        Assert-NotBusinessInstance -ServerUuid $identity.ServerUuid -DataDir $identity.DataDir -Port $identity.Port -Context 'run.ps1 -Mode Test -Stop'
        if ((Resolve-ComparablePath $identity.DataDir) -ne (Resolve-ComparablePath $TestDataDir)) {
            throw "TEST_DATADIR_MISMATCH: listener on port $TestPort serves datadir $($identity.DataDir); expected the dedicated test datadir. Refusing to stop an unverified instance."
        }
        foreach ($candidate in (Get-TestRootPasswords)) {
            $previous = $env:MYSQL_PWD; $env:MYSQL_PWD = $candidate
            try { & $MySqlAdmin --no-defaults --protocol=TCP -h 127.0.0.1 -P $TestPort -u root shutdown 2>$null } finally { if ($null -eq $previous) { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue } else { $env:MYSQL_PWD = $previous } }
            if ($LASTEXITCODE -eq 0) { Write-Host "[run] 专用测试实例（$TestPort）已停止。"; return }
        }
        throw 'TEST_SHUTDOWN_FAILED: cannot stop the dedicated test instance with the local root credentials.'
    }
    Start-MySqlInstance -DataDir $TestDataDir -Port $TestPort -LogPrefix 'p0-test-mysql'
    $identity = Get-TestInstanceIdentity
    if (-not $identity) { throw 'TEST_IDENTITY_UNVERIFIABLE: cannot verify the dedicated test instance with the local root credentials.' }
    Assert-NotBusinessInstance -ServerUuid $identity.ServerUuid -DataDir $identity.DataDir -Port $identity.Port -Context 'run.ps1 -Mode Test'
    if ($identity.Port -ne $TestPort) { throw "TEST_PORT_MISMATCH: instance reports port $($identity.Port), expected $TestPort." }
    if ((Resolve-ComparablePath $identity.DataDir) -ne (Resolve-ComparablePath $TestDataDir)) {
        throw "TEST_DATADIR_MISMATCH: listener on port $TestPort serves datadir $($identity.DataDir); expected the dedicated test datadir $TestDataDir."
    }
    $autoCnfUuid = $null
    foreach ($line in (Get-Content -LiteralPath (Join-Path $TestDataDir 'auto.cnf'))) {
        if ($line -match '^server-uuid=(.+)$') { $autoCnfUuid = $Matches[1].Trim() }
    }
    if (-not $autoCnfUuid -or $identity.ServerUuid.Trim().ToLowerInvariant() -ne $autoCnfUuid.ToLowerInvariant()) {
        throw "TEST_AUTOCNF_MISMATCH: live server_uuid $($identity.ServerUuid) differs from the data directory auto.cnf identity $autoCnfUuid."
    }
    $testUuid = $identity.ServerUuid.Trim()

    # 初始化专用测试库与测试账号（随机密码，写入私密 .runtime/test-env.ps1，绝不打印）
    $testPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24)).ToLowerInvariant()
    $provision = "CREATE DATABASE IF NOT EXISTS zhishen_test CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci; " +
        "CREATE USER IF NOT EXISTS 'zhishen_test'@'127.0.0.1' IDENTIFIED BY '$testPassword'; " +
        "CREATE USER IF NOT EXISTS 'zhishen_test'@'localhost' IDENTIFIED BY '$testPassword'; " +
        "ALTER USER 'zhishen_test'@'127.0.0.1' IDENTIFIED BY '$testPassword'; " +
        "ALTER USER 'zhishen_test'@'localhost' IDENTIFIED BY '$testPassword'; " +
        "GRANT ALL PRIVILEGES ON zhishen_test.* TO 'zhishen_test'@'127.0.0.1'; " +
        "GRANT ALL PRIVILEGES ON zhishen_test.* TO 'zhishen_test'@'localhost';"
    foreach ($candidate in (Get-TestRootPasswords)) {
        $previous = $env:MYSQL_PWD; $env:MYSQL_PWD = $candidate
        try { $provision | & $MySqlBin --no-defaults --protocol=TCP -h 127.0.0.1 -P $TestPort -u root 2>$null } finally { if ($null -eq $previous) { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue } else { $env:MYSQL_PWD = $previous } }
        if ($LASTEXITCODE -eq 0) { break }
    }
    if ($LASTEXITCODE -ne 0) { throw 'TEST_PROVISION_FAILED: cannot provision the dedicated test schema with the local root credentials.' }

    $testUrl = "jdbc:mysql://127.0.0.1:$TestPort/zhishen_test?useUnicode=true&characterEncoding=UTF-8&serverTimezone=UTC&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true&useSSL=false"
    $env:DB_USER = 'zhishen_test'
    $env:DB_PASSWORD = $testPassword
    $env:TEST_DB_URL = $testUrl
    $env:TEST_SERVER_UUID = $testUuid
    $env:TEST_DATA_DIR = $TestDataDir
    $envFileContent = @(
        '$env:DB_USER=''zhishen_test'''
        '$env:DB_PASSWORD=''' + $testPassword + ''''
        '$env:TEST_DB_URL=''' + $testUrl + ''''
        '$env:TEST_SERVER_UUID=''' + $testUuid + ''''
        '$env:TEST_DATA_DIR=''' + $TestDataDir + ''''
    ) -join "`n"
    Set-Content -LiteralPath (Join-Path $root '.runtime\test-env.ps1') -Value $envFileContent -Encoding Ascii
    Write-Host '[run] 专用测试实例已就绪并完成身份校验：'
    Write-Host ("[run]   server_uuid=$testUuid")
    Write-Host ("[run]   port=$TestPort datadir=$TestDataDir")
    Write-Host ('[run]   TEST_DB_URL=' + $testUrl)
    Write-Host '[run]   DB_USER=zhishen_test（密码见 .runtime/test-env.ps1，绝不打印）'
    Write-Host '[run] 测试环境变量已写入 .runtime/test-env.ps1；运行测试前执行：'
    Write-Host '[run]   . .\.runtime\test-env.ps1'
    Write-Host '[run]   .\scripts\test.ps1 -Mysql'
    Write-Host '[run] 停止测试实例：.\scripts\run.ps1 -Mode Test -Stop'
}

switch ($Mode) {
    'Demo' {
        Assert-BusinessInstanceOnline
        Write-Host '[run] 模型外发保持关闭（默认安全）。获准联网请用 -Mode ApprovedNetwork。'
        & (Join-Path $PSScriptRoot 'start.ps1') -Build:$Build
    }
    'Test' {
        Invoke-TestMode
    }
    'ApprovedNetwork' {
        Assert-BusinessInstanceOnline
        if ([string]::IsNullOrWhiteSpace($env:DEEPSEEK_API_KEY)) {
            throw 'ApprovedNetwork requires DEEPSEEK_API_KEY configured in this session (the key is never stored in source files).'
        }
        $env:REVIEW_PROVIDER = 'http'
        $env:REVIEW_EXTERNAL_ENABLED = 'true'
        $env:MODEL_ENDPOINT = 'https://api.deepseek.com/chat/completions'
        $env:MODEL_NAME = 'deepseek-flash'
        $env:MODEL_API_KEY = $env:DEEPSEEK_API_KEY
        $env:MODEL_ALLOW_LOCAL_HTTP = 'false'
        if ([string]::IsNullOrWhiteSpace($env:MODEL_CONNECT_TIMEOUT)) { $env:MODEL_CONNECT_TIMEOUT = '5s' }
        if ([string]::IsNullOrWhiteSpace($env:MODEL_DEADLINE)) { $env:MODEL_DEADLINE = '60s' }
        if ([string]::IsNullOrWhiteSpace($env:MODEL_MAX_TOKENS)) { $env:MODEL_MAX_TOKENS = '8192' }
        Write-Host '[run] ============================================================'
        Write-Host '[run] 已显式开启模型联网开关（DeepSeek deepseek-flash）。'
        Write-Host '[run] 预算红线：新增活动总额 30 元、最多 50 次模型调用（含 Search/Fetch）。'
        Write-Host '[run] 历史费用仍未核清：P0 期间一律不发起真实调用；本轮不会自动触发付费。'
        Write-Host '[run] ============================================================'
        & (Join-Path $PSScriptRoot 'start.ps1') -Build:$Build
    }
}
