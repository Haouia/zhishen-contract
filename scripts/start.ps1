param([switch]$Build)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
Set-Location -LiteralPath $root
foreach ($key in @('DB_URL', 'DB_USER', 'DB_PASSWORD')) {
    if (-not [Environment]::GetEnvironmentVariable($key)) { throw "Missing $key. See README.md; no database is created by this script." }
}
if ($Build -or -not (Test-Path -LiteralPath 'target/contract-site-6.0.0.jar')) {
    & mvn -B package
    if ($LASTEXITCODE -ne 0) { throw 'Maven build failed' }
}
& java '-Duser.timezone=UTC' -jar target/contract-site-6.0.0.jar
exit $LASTEXITCODE
