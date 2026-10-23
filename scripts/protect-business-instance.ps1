<#
.SYNOPSIS
P0 业务实例保护校验函数（docs/33 §2.1.3）。供 scripts/、.runtime/、tests/ 中的
清理/重置/恢复类脚本点调用，防止任何测试或恢复操作触碰业务 MySQL 实例。
规则：禁止凭端口判断安全 —— 必须同时核对 server_uuid 与数据目录身份；
13316 与业务库名（zhishen_demo / zhishen_test）一律拒绝；
测试与恢复只能用专用测试/恢复实例（候选端口 13317/13318 同样必须核对身份）。
本模块不包含任何凭据，凭据只从调用方环境变量读取，绝不打印。
#>
Set-StrictMode -Version Latest

# ---- 钉死的业务实例身份（由 P0 基线备份记录核实，见 docs/34） ----
$script:BusinessServerUuid = '509958e0-c777-11f1-bf17-00ff8f7e4ddb'
$script:BusinessDataDir    = 'C:\Users\legion\Desktop\project-01\.runtime-v6\mysql'
$script:BusinessPort       = 13316
$script:BusinessDatabases  = @('zhishen_demo', 'zhishen_test')

function Resolve-ComparablePath([string]$Path) {
    if ([string]::IsNullOrWhiteSpace($Path)) { return '' }
    return [IO.Path]::GetFullPath($Path).TrimEnd('\', '/').ToLowerInvariant()
}

<#
.SYNOPSIS 判断 server_uuid / 数据目录 / 端口是否属于受保护业务实例。
#>
function Test-BusinessInstanceIdentity {
    param([string]$ServerUuid, [string]$DataDir, [int]$Port)
    if ($Port -eq $script:BusinessPort) { return $true }
    if (-not [string]::IsNullOrWhiteSpace($ServerUuid) -and $ServerUuid.Trim().ToLowerInvariant() -eq $script:BusinessServerUuid) { return $true }
    if (Resolve-ComparablePath $DataDir -eq (Resolve-ComparablePath $script:BusinessDataDir)) { return $true }
    return $false
}

<#
.SYNOPSIS 查询活实例身份。仅执行 SELECT @@server_uuid,@@port,@@datadir，只读。
#>
function Get-MySqlInstanceIdentity {
    param(
        [Parameter(Mandatory)][string]$Host,
        [Parameter(Mandatory)][int]$Port,
        [Parameter(Mandatory)][string]$User,
        [string]$Password = $env:DB_PASSWORD,
        [string]$MySqlBin = 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe'
    )
    $previous = $env:MYSQL_PWD
    $env:MYSQL_PWD = $Password
    try {
        $rows = @(& $MySqlBin --no-defaults --protocol=TCP -h $Host -P $Port -u $User --batch --raw --skip-column-names -e 'SELECT @@server_uuid,@@port,@@datadir,@@version' 2>$null)
        if ($LASTEXITCODE -ne 0 -or $rows.Count -lt 1) { throw "Cannot read instance identity on ${Host}:${Port} (mysql exit $LASTEXITCODE)" }
        $parts = ($rows[0] -split "`t")
        if ($parts.Count -lt 3) { throw "Unexpected identity output on ${Host}:${Port}" }
        return [ordered]@{ ServerUuid = $parts[0]; Port = [int]$parts[1]; DataDir = $parts[2]; Version = if($parts.Count -ge 4){$parts[3]}else{''} }
    }
    finally {
        if ($null -eq $previous) { Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue } else { $env:MYSQL_PWD = $previous }
    }
}

<#
.SYNOPSIS 断言"不是业务实例"。清理/重置/恢复路径必须通过此断言。
#>
function Assert-NotBusinessInstance {
    param(
        [Parameter(Mandatory)][string]$ServerUuid,
        [Parameter(Mandatory)][string]$DataDir,
        [Parameter(Mandatory)][int]$Port,
        [string]$Context = 'protected operation'
    )
    if (Test-BusinessInstanceIdentity -ServerUuid $ServerUuid -DataDir $DataDir -Port $Port) {
        throw "BUSINESS_INSTANCE_PROTECTED: refused to run [$Context] against the business MySQL instance (uuid/datadir/port 13316 match). Test and recovery operations must use a dedicated test instance."
    }
}

<#
.SYNOPSIS 断言数据库名不是受保护业务库名。
#>
function Assert-NotBusinessDatabase {
    param([Parameter(Mandatory)][string]$Database, [string]$Context = 'protected operation')
    if ($Database -in $script:BusinessDatabases) {
        throw "BUSINESS_DATABASE_PROTECTED: refused to run [$Context] against protected database '$Database'. Use a dedicated test schema on a dedicated test instance."
    }
}

<#
.SYNOPSIS 校验并保护 TEST_DB_URL（jdbc url）与其实例身份：
  必须是本机 zhishen_test；端口不能是 13316；实例身份不得为业务实例。
  返回解析结果 @{Host;Port;Database}。
#>
function Assert-ProtectedTestDatabaseUrl {
    param(
        [Parameter(Mandatory)][string]$Url,
        [string]$User = $env:DB_USER,
        [string]$Password = $env:DB_PASSWORD,
        [string]$MySqlBin = 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe',
        [string]$Context = 'test reset'
    )
    if ($Url -notmatch '^jdbc:mysql://(127\.0\.0\.1|localhost):(\d+)/zhishen_test(?:\?.*)?$') {
        throw "TEST_DB_URL must explicitly point to local zhishen_test on a dedicated test instance (got: '$Url')"
    }
    $hostPart = $Matches[1]; $port = [int]$Matches[2]
    if ($port -eq $script:BusinessPort) {
        throw "BUSINESS_PORT_PROTECTED: refused [$Context] against port $port (business instance). Ports alone are not proof of safety; use a dedicated test instance."
    }
    if (-not $User) { throw 'DB_USER is required to verify test instance identity' }
    $identity = Get-MySqlInstanceIdentity -Host $hostPart -Port $port -User $User -Password $Password -MySqlBin $MySqlBin
    Assert-NotBusinessInstance -ServerUuid $identity.ServerUuid -DataDir $identity.DataDir -Port $identity.Port -Context $Context
    return [ordered]@{ Host = $hostPart; Port = $port; Database = 'zhishen_test'; ServerUuid = $identity.ServerUuid; DataDir = $identity.DataDir }
}

# 本模块以 dot-source 方式被 scripts/、.runtime/、tests/ 调用，函数直接在调用方作用域可见。
# 不调用 Export-ModuleMember（它仅允许在真实模块内使用，dot-source 会报错）。
