param([switch]$Mysql)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath (Split-Path $PSScriptRoot -Parent)
if ($Mysql) {
    if ($env:TEST_DB_URL -notmatch '^jdbc:mysql://(127\.0\.0\.1|localhost):\d+/zhishen_test(?:\?.*)?$') {
        throw 'TEST_DB_URL must explicitly point to local zhishen_test. All its business tables will be reset.'
    }
    if (-not $env:DB_USER -or -not $env:DB_PASSWORD) { throw 'Set DB_USER and DB_PASSWORD for the isolated test schema' }
    $env:RUN_MYSQL_TESTS = 'true'
} else { $env:RUN_MYSQL_TESTS = 'false' }
& mvn -B test
exit $LASTEXITCODE
